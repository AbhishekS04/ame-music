package proxy

import (
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

func TestExtractSAPISID(t *testing.T) {
	cookie := "VISITOR_INFO1_LIVE=abc; __Secure-3PAPISID=fallback123; SAPISID=primary456; SID=xyz"
	if got := ExtractSAPISID(cookie); got != "primary456" {
		t.Fatalf("expected primary456, got %q", got)
	}
	fallbackCookie := "__Secure-3PAPISID=fallback123; SID=xyz"
	if got := ExtractSAPISID(fallbackCookie); got != "fallback123" {
		t.Fatalf("expected fallback123, got %q", got)
	}
}

func TestComputeSAPISIDHash(t *testing.T) {
	fixed := time.Unix(1700000000, 0)
	got := ComputeSAPISIDHash("secret", "https://music.youtube.com", fixed)
	if len(got) < 20 || got[:22] != "SAPISIDHASH 1700000000" {
		t.Fatalf("unexpected SAPISIDHASH format: %q", got)
	}
}

func TestHandleYouTube_RejectsDisallowedHostAndPath(t *testing.T) {
	req := httptest.NewRequest(http.MethodGet, "/api/proxy/yt?url=https://evil.example.com/youtubei/v1/browse", nil)
	rec := httptest.NewRecorder()
	HandleYouTube(rec, req)
	if rec.Code != http.StatusForbidden {
		t.Fatalf("expected 403 for disallowed host, got %d", rec.Code)
	}

	req2 := httptest.NewRequest(http.MethodGet, "/api/proxy/yt?url=https://music.youtube.com/account", nil)
	rec2 := httptest.NewRecorder()
	HandleYouTube(rec2, req2)
	if rec2.Code != http.StatusForbidden {
		t.Fatalf("expected 403 for disallowed path, got %d", rec2.Code)
	}
}

func TestHandleMedia_RejectsDisallowedHost(t *testing.T) {
	req := httptest.NewRequest(http.MethodGet, "/api/proxy/media?url=https://example.com/videoplayback", nil)
	rec := httptest.NewRecorder()
	HandleMedia(rec, req)
	if rec.Code != http.StatusForbidden {
		t.Fatalf("expected 403 for non-googlevideo host, got %d", rec.Code)
	}
}

func TestHandleHTTP_RejectsDisallowedHost(t *testing.T) {
	req := httptest.NewRequest(http.MethodGet, "/api/proxy/http?url=http://169.254.169.254/latest/meta-data/", nil)
	rec := httptest.NewRecorder()
	HandleHTTP(rec, req)
	if rec.Code != http.StatusForbidden {
		t.Fatalf("expected 403 for non-https internal host, got %d", rec.Code)
	}
}
