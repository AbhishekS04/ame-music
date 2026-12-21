package proxy

import (
	"crypto/sha1"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"time"
)

const (
	musicOrigin   = "https://music.youtube.com"
	youtubeOrigin = "https://www.youtube.com"
	spotifyOrigin = "https://open.spotify.com"
)

var (
	ytHosts = map[string]bool{
		"www.youtube.com":   true,
		"music.youtube.com": true,
		"s.youtube.com":     true,
	}

	httpAllowedHosts = map[string]bool{
		"lrc.red":                         true,
		"lyrics-api.binimum.org":          true,
		"lyrics-api.boidu.dev":            true,
		"unison.boidu.dev":                true,
		"lyrics.paxsenix.org":             true,
		"api.paxsenix.org":                true,
		"lyricsplus.prjktla.my.id":        true,
		"lyricsplus.atomix.one":           true,
		"lyricsplus.binimum.org":          true,
		"lyricsplus.prjktla.workers.dev":  true,
		"lyricsplus-seven.vercel.app":     true,
		"lyrics-plus-backend.vercel.app":  true,
		"lrclib.net":                      true,
		"mobileservice.kugou.com":         true,
		"lyrics.kugou.com":                true,
		"apic.musixmatch.com":             true,
		"www.musixmatch.com":              true,
		"genius.com":                      true,
		"music.apple.com":                 true,
		"amp-api.music.apple.com":         true,
		"open.spotify.com":                true,
		"open.spotifycdn.com":             true,
		"clienttoken.spotify.com":         true,
		"api-partner.spotify.com":         true,
		"api.spotify.com":                 true,
		"itunes.apple.com":                true,
	}

	spotifyCookieHosts = map[string]bool{
		"open.spotify.com":        true,
		"clienttoken.spotify.com": true,
		"api-partner.spotify.com": true,
	}

	ytAnonPrefixes = []string{
		"/youtubei/v1/",
		"/sw.js_data",
		"/iframe_api",
		"/s/player/",
		"/api/jnn/",
	}

	ytSignedPrefixes = []string{
		"/youtubei/v1/",
		"/api/stats/playback",
		"/api/stats/watchtime",
		"/api/stats/atr",
	}

	httpClient = &http.Client{
		Timeout: 30 * time.Second,
	}

	mediaClient = &http.Client{
		Timeout: 0, // Streaming responses use ResponseController deadlines.
	}
)

func parseTargetURL(raw string) (*url.URL, error) {
	if raw == "" {
		return nil, fmt.Errorf("missing url parameter")
	}
	u, err := url.Parse(raw)
	if err != nil || u.Scheme != "https" || u.Hostname() == "" {
		return nil, fmt.Errorf("invalid target url")
	}
	return u, nil
}

func hasPrefixAny(path string, prefixes []string) bool {
	for _, p := range prefixes {
		if strings.HasPrefix(path, p) {
			return true
		}
	}
	return false
}

// ExtractSAPISID extracts the SAPISID (or __Secure-3PAPISID / __Secure-1PAPISID) value from a Cookie header string.
func ExtractSAPISID(cookieHeader string) string {
	var fallback string
	for _, part := range strings.Split(cookieHeader, ";") {
		kv := strings.SplitN(strings.TrimSpace(part), "=", 2)
		if len(kv) != 2 {
			continue
		}
		name, val := strings.TrimSpace(kv[0]), strings.TrimSpace(kv[1])
		switch name {
		case "SAPISID":
			return val
		case "__Secure-3PAPISID", "__Secure-1PAPISID":
			if fallback == "" {
				fallback = val
			}
		}
	}
	return fallback
}

// ComputeSAPISIDHash computes `SAPISIDHASH <ts>_<sha1(ts + " " + sapisid + " " + origin)>`.
func ComputeSAPISIDHash(sapisid, origin string, now time.Time) string {
	ts := now.Unix()
	sum := sha1.Sum([]byte(fmt.Sprintf("%d %s %s", ts, sapisid, origin)))
	return fmt.Sprintf("SAPISIDHASH %d_%s", ts, hex.EncodeToString(sum[:]))
}

// HandleYouTube proxies YouTube InnerTube, BotGuard, player script, and optional signed stats/library calls.
func HandleYouTube(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet && r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	target, err := parseTargetURL(r.URL.Query().Get("url"))
	if err != nil || !ytHosts[target.Hostname()] {
		http.Error(w, "forbidden target url", http.StatusForbidden)
		return
	}

	cookieHeader := strings.TrimSpace(r.Header.Get("X-Ame-Yt-Cookie"))
	signed := cookieHeader != ""
	if signed {
		if !hasPrefixAny(target.Path, ytSignedPrefixes) {
			http.Error(w, "forbidden signed path", http.StatusForbidden)
			return
		}
	} else {
		if !hasPrefixAny(target.Path, ytAnonPrefixes) {
			http.Error(w, "forbidden anonymous path", http.StatusForbidden)
			return
		}
	}

	req, err := http.NewRequestWithContext(r.Context(), r.Method, target.String(), r.Body)
	if err != nil {
		http.Error(w, "bad upstream request", http.StatusBadRequest)
		return
	}

	// Copy safe client headers
	for _, h := range []string{"Content-Type", "Accept", "Accept-Language", "X-Youtube-Client-Name", "X-Youtube-Client-Version", "X-Goog-Visitor-Id", "X-Goog-Api-Key", "X-User-Agent"} {
		if v := r.Header.Get(h); v != "" {
			req.Header.Set(h, v)
		}
	}
	if req.Header.Get("Content-Type") == "" && r.Method == http.MethodPost {
		req.Header.Set("Content-Type", "application/json")
	}

	// BotGuard (/api/jnn/) rejects a rewritten YouTube Origin; all other YouTube calls need YouTube's Origin.
	impersonateOrigin := ""
	if !strings.HasPrefix(target.Path, "/api/jnn/") {
		if target.Hostname() == "music.youtube.com" || target.Hostname() == "s.youtube.com" {
			impersonateOrigin = musicOrigin
		} else {
			impersonateOrigin = youtubeOrigin
		}
		req.Header.Set("Origin", impersonateOrigin)
		req.Header.Set("Referer", impersonateOrigin+"/")
		req.Header.Set("X-Origin", impersonateOrigin)
	}

	if signed {
		sapisid := ExtractSAPISID(cookieHeader)
		if sapisid == "" {
			http.Error(w, "missing SAPISID in X-Ame-Yt-Cookie", http.StatusUnauthorized)
			return
		}
		signOrigin := impersonateOrigin
		if signOrigin == "" {
			signOrigin = musicOrigin
		}
		req.Header.Set("Authorization", ComputeSAPISIDHash(sapisid, signOrigin, time.Now()))
		req.Header.Set("Cookie", cookieHeader)
		if authUser := r.Header.Get("X-Ame-Yt-AuthUser"); authUser != "" {
			req.Header.Set("X-Goog-AuthUser", authUser)
		}
		if pageId := r.Header.Get("X-Ame-Yt-PageId"); pageId != "" {
			req.Header.Set("X-Goog-PageId", pageId)
		}
	}

	resp, err := httpClient.Do(req)
	if err != nil {
		http.Error(w, "upstream error", http.StatusBadGateway)
		return
	}
	defer resp.Body.Close()

	copyResponseHeaders(w, resp)
	w.Header().Set("X-Ame-Final-Url", resp.Request.URL.String())
	w.WriteHeader(resp.StatusCode)
	_, _ = io.Copy(w, resp.Body)
}

// HandleMedia proxies googlevideo.com audio/video and SABR streams from the same egress IP as /player.
func HandleMedia(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet && r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	target, err := parseTargetURL(r.URL.Query().Get("url"))
	if err != nil || !strings.HasSuffix(target.Hostname(), ".googlevideo.com") {
		http.Error(w, "forbidden media host", http.StatusForbidden)
		return
	}

	// Extend write deadline for large media chunks.
	rc := http.NewResponseController(w)
	_ = rc.SetWriteDeadline(time.Now().Add(5 * time.Minute))

	req, err := http.NewRequestWithContext(r.Context(), r.Method, target.String(), r.Body)
	if err != nil {
		http.Error(w, "bad media request", http.StatusBadRequest)
		return
	}

	for _, h := range []string{"Range", "Content-Type", "Accept"} {
		if v := r.Header.Get(h); v != "" {
			req.Header.Set(h, v)
		}
	}

	// VISIONOS direct URLs reject Origin/Referer; all other googlevideo requests expect www.youtube.com.
	if target.Query().Get("c") != "VISIONOS" {
		req.Header.Set("Origin", youtubeOrigin)
		req.Header.Set("Referer", youtubeOrigin+"/")
	}

	resp, err := mediaClient.Do(req)
	if err != nil {
		http.Error(w, "media upstream error", http.StatusBadGateway)
		return
	}
	defer resp.Body.Close()

	for _, h := range []string{"Content-Type", "Content-Length", "Content-Range", "Accept-Ranges", "Cache-Control"} {
		if v := resp.Header.Get(h); v != "" {
			w.Header().Set(h, v)
		}
	}
	w.WriteHeader(resp.StatusCode)
	_, _ = io.Copy(w, resp.Body)
}

// HandleHTTP proxies allowlisted lyrics, Apple Music, and Spotify endpoints without CORS restrictions.
func HandleHTTP(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet && r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	target, err := parseTargetURL(r.URL.Query().Get("url"))
	if err != nil || !httpAllowedHosts[target.Hostname()] {
		http.Error(w, "forbidden target host", http.StatusForbidden)
		return
	}

	req, err := http.NewRequestWithContext(r.Context(), r.Method, target.String(), r.Body)
	if err != nil {
		http.Error(w, "bad upstream request", http.StatusBadRequest)
		return
	}

	if rawHeaders := r.Header.Get("X-Ame-Target-Headers"); rawHeaders != "" {
		var custom map[string]string
		if err := json.Unmarshal([]byte(rawHeaders), &custom); err == nil {
			for k, v := range custom {
				lk := strings.ToLower(k)
				if lk == "cookie" || lk == "host" {
					continue
				}
				req.Header.Set(k, v)
			}
		}
	}
	if ct := r.Header.Get("Content-Type"); ct != "" && req.Header.Get("Content-Type") == "" {
		req.Header.Set("Content-Type", ct)
	}
	if req.Header.Get("Accept") == "" {
		req.Header.Set("Accept", "application/json, text/plain, */*")
	}

	if spotifyCookieHosts[target.Hostname()] {
		if spDc := strings.TrimSpace(r.Header.Get("X-Ame-Sp-Dc")); spDc != "" {
			req.Header.Set("Cookie", "sp_dc="+spDc)
		}
		if req.Header.Get("Origin") == "" {
			req.Header.Set("Origin", spotifyOrigin)
			req.Header.Set("Referer", spotifyOrigin+"/")
		}
	}

	resp, err := httpClient.Do(req)
	if err != nil {
		http.Error(w, "upstream error", http.StatusBadGateway)
		return
	}
	defer resp.Body.Close()

	copyResponseHeaders(w, resp)
	w.Header().Set("X-Ame-Final-Url", resp.Request.URL.String())
	w.WriteHeader(resp.StatusCode)
	_, _ = io.Copy(w, resp.Body)
}

func copyResponseHeaders(w http.ResponseWriter, resp *http.Response) {
	for _, h := range []string{"Content-Type", "Cache-Control", "Retry-After"} {
		if v := resp.Header.Get(h); v != "" {
			w.Header().Set(h, v)
		}
	}
}
