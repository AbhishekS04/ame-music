package hub

import (
	"errors"
	"sync"
	"time"

	"github.com/gorilla/websocket"
)

const sendQueueSize = 64

var errConnClosed = errors.New("connection closed")
var errSlowConsumer = errors.New("slow consumer")

// SafeConn wraps *websocket.Conn with a bounded outbound queue and single writer
// goroutine so slow readers can never stall broadcasts or other rooms.
type SafeConn struct {
	conn      *websocket.Conn
	send      chan interface{}
	done      chan struct{}
	closeOnce sync.Once
}

func NewSafeConn(conn *websocket.Conn) *SafeConn {
	sc := &SafeConn{
		conn: conn,
		send: make(chan interface{}, sendQueueSize),
		done: make(chan struct{}),
	}
	go sc.writeLoop()
	return sc
}

func (s *SafeConn) writeLoop() {
	for {
		select {
		case <-s.done:
			// Drain at most one final frame (e.g. FrameBye) if immediately queued, then exit.
			select {
			case msg := <-s.send:
				_ = s.conn.SetWriteDeadline(time.Now().Add(2 * time.Second))
				_ = s.conn.WriteJSON(msg)
			default:
			}
			_ = s.conn.Close()
			return
		case msg := <-s.send:
			_ = s.conn.SetWriteDeadline(time.Now().Add(5 * time.Second))
			if err := s.conn.WriteJSON(msg); err != nil {
				_ = s.Close()
				return
			}
		}
	}
}

// WriteJSON enqueues a JSON message without blocking. If the client's send queue
// is full, the slow connection is closed immediately.
func (s *SafeConn) WriteJSON(v interface{}) error {
	select {
	case <-s.done:
		return errConnClosed
	default:
	}
	select {
	case s.send <- v:
		return nil
	case <-s.done:
		return errConnClosed
	default:
		_ = s.Close()
		return errSlowConsumer
	}
}

func (s *SafeConn) Close() error {
	s.closeOnce.Do(func() {
		close(s.done)
	})
	return nil
}

// Hub coordinates active WebSocket connections across rooms.
type Hub struct {
	mu      sync.RWMutex
	sockets map[string]map[string]*SafeConn // code -> memberId -> SafeConn
}

func NewHub() *Hub {
	return &Hub{
		sockets: make(map[string]map[string]*SafeConn),
	}
}

func (h *Hub) Attach(code, memberId string, conn *websocket.Conn) *SafeConn {
	sc := NewSafeConn(conn)
	h.mu.Lock()
	room, ok := h.sockets[code]
	if !ok {
		room = make(map[string]*SafeConn)
		h.sockets[code] = room
	}
	prev := room[memberId]
	room[memberId] = sc
	h.mu.Unlock()

	// Close previous connection outside lock so it doesn't stall other parties
	if prev != nil && prev != sc {
		_ = prev.Close()
	}
	return sc
}

func (h *Hub) Detach(code, memberId string, sc *SafeConn) {
	h.mu.Lock()
	defer h.mu.Unlock()

	room, ok := h.sockets[code]
	if !ok {
		return
	}
	if room[memberId] == sc {
		delete(room, memberId)
	}
	if len(room) == 0 {
		delete(h.sockets, code)
	}
}

func (h *Hub) DropParty(code string) {
	h.mu.Lock()
	room := h.sockets[code]
	delete(h.sockets, code)
	h.mu.Unlock()

	if room != nil {
		for _, sc := range room {
			_ = sc.Close()
		}
	}
}

func (h *Hub) MembersOnline(code string) []string {
	h.mu.RLock()
	defer h.mu.RUnlock()

	room := h.sockets[code]
	if room == nil {
		return nil
	}
	members := make([]string, 0, len(room))
	for mid := range room {
		members = append(members, mid)
	}
	return members
}

func (h *Hub) ActiveCodes() []string {
	h.mu.RLock()
	defer h.mu.RUnlock()

	codes := make([]string, 0, len(h.sockets))
	for c := range h.sockets {
		codes = append(codes, c)
	}
	return codes
}

func (h *Hub) Send(code, memberId string, payload interface{}) {
	h.mu.RLock()
	room := h.sockets[code]
	var target *SafeConn
	if room != nil {
		target = room[memberId]
	}
	h.mu.RUnlock()

	if target != nil {
		_ = target.WriteJSON(payload)
	}
}

func (h *Hub) CloseMember(code, memberId string) {
	h.mu.RLock()
	room := h.sockets[code]
	var target *SafeConn
	if room != nil {
		target = room[memberId]
	}
	h.mu.RUnlock()
	if target != nil {
		_ = target.Close()
	}
}

func (h *Hub) Broadcast(code string, payload interface{}, skipMemberId string) {
	h.mu.RLock()
	room := h.sockets[code]
	if room == nil || len(room) == 0 {
		h.mu.RUnlock()
		return
	}
	targets := make([]*SafeConn, 0, len(room))
	for mid, sc := range room {
		if mid != skipMemberId {
			targets = append(targets, sc)
		}
	}
	h.mu.RUnlock()

	for _, sc := range targets {
		_ = sc.WriteJSON(payload)
	}
}
