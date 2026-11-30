// Command server is a small sync backend for the Bug Tracker app.
//
//	GET    /api/issues?since=N   changes after revision N, tombstones included
//	PUT    /api/issues/{id}      create or update (idempotent, last-write-wins)
//	DELETE /api/issues/{id}?updatedAt=T   tombstone (idempotent, last-write-wins)
//	GET    /health
//
// Run: go run . -addr :8080 -data issues.json
// The Android emulator reaches it at http://10.0.2.2:8080/.
// Use -fail-rate 0.3 to make 30% of writes return 503 and watch the app retry.
package main

import (
	"encoding/json"
	"errors"
	"flag"
	"log"
	"math/rand/v2"
	"net/http"
	"os"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
)

const titleMax = 120

var (
	validPriority = map[string]bool{"LOW": true, "MEDIUM": true, "HIGH": true, "CRITICAL": true}
	validStatus   = map[string]bool{"OPEN": true, "IN_PROGRESS": true, "RESOLVED": true, "CLOSED": true}
	uuidPattern   = regexp.MustCompile(`^[0-9a-fA-F-]{36}$`)
)

// Issue is the wire format shared with the app's IssueDto.
type Issue struct {
	ID          string `json:"id"`
	Title       string `json:"title"`
	Description string `json:"description"`
	Priority    string `json:"priority"`
	Status      string `json:"status"`
	CreatedAt   int64  `json:"createdAt"`
	UpdatedAt   int64  `json:"updatedAt"`
	Deleted     bool   `json:"deleted"`
	Revision    int64  `json:"revision"`
}

type changeSet struct {
	Issues         []Issue `json:"issues"`
	LatestRevision int64   `json:"latestRevision"`
}

// Store keeps every issue, including tombstones, and a revision counter that
// increases on every write. Clients pull "everything after revision N", which
// avoids relying on device clocks for the sync cursor.
type Store struct {
	mu       sync.Mutex
	issues   map[string]Issue
	revision int64
	path     string // optional JSON file for persistence
}

func NewStore(path string) (*Store, error) {
	s := &Store{issues: map[string]Issue{}, path: path}
	if path == "" {
		return s, nil
	}
	data, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		return s, nil
	}
	if err != nil {
		return nil, err
	}
	var saved changeSet
	if err := json.Unmarshal(data, &saved); err != nil {
		return nil, err
	}
	for _, is := range saved.Issues {
		s.issues[is.ID] = is
	}
	s.revision = saved.LatestRevision
	return s, nil
}

// Put stores the issue unless the server already holds a newer version.
// It returns the copy it kept, so the client can adopt the winner.
func (s *Store) Put(in Issue) Issue {
	s.mu.Lock()
	defer s.mu.Unlock()
	if existing, ok := s.issues[in.ID]; ok && existing.UpdatedAt > in.UpdatedAt {
		return existing // stale write loses
	}
	s.revision++
	in.Deleted = false
	in.Revision = s.revision
	s.issues[in.ID] = in
	s.persist()
	return in
}

// Delete records a tombstone unless the server holds a newer edit.
func (s *Store) Delete(id string, updatedAt int64) Issue {
	s.mu.Lock()
	defer s.mu.Unlock()
	existing, ok := s.issues[id]
	if ok && existing.UpdatedAt > updatedAt {
		return existing // stale delete loses
	}
	if !ok {
		existing = Issue{ID: id, CreatedAt: updatedAt}
	}
	s.revision++
	existing.Deleted = true
	existing.UpdatedAt = updatedAt
	existing.Revision = s.revision
	s.issues[id] = existing
	s.persist()
	return existing
}

func (s *Store) ChangesSince(since int64) changeSet {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := changeSet{Issues: []Issue{}, LatestRevision: s.revision}
	for _, is := range s.issues {
		if is.Revision > since {
			out.Issues = append(out.Issues, is)
		}
	}
	sort.Slice(out.Issues, func(i, j int) bool { return out.Issues[i].Revision < out.Issues[j].Revision })
	return out
}

// persist writes the store to disk. Caller holds the lock.
func (s *Store) persist() {
	if s.path == "" {
		return
	}
	all := changeSet{Issues: make([]Issue, 0, len(s.issues)), LatestRevision: s.revision}
	for _, is := range s.issues {
		all.Issues = append(all.Issues, is)
	}
	data, _ := json.MarshalIndent(all, "", "  ")
	tmp := s.path + ".tmp"
	if err := os.WriteFile(tmp, data, 0o644); err == nil {
		_ = os.Rename(tmp, s.path) // atomic replace
	} else {
		log.Printf("persist: %v", err)
	}
}

func validate(in Issue, pathID string) string {
	switch {
	case in.ID != pathID:
		return "id in body must match the URL"
	case !uuidPattern.MatchString(in.ID):
		return "id must be a UUID"
	case strings.TrimSpace(in.Title) == "":
		return "title is required"
	case len([]rune(in.Title)) > titleMax:
		return "title is too long"
	case !validPriority[in.Priority]:
		return "unknown priority"
	case !validStatus[in.Status]:
		return "unknown status"
	case in.CreatedAt <= 0 || in.UpdatedAt < in.CreatedAt:
		return "invalid timestamps"
	}
	return ""
}

// NewHandler wires the routes. failRate (0..1) injects 503s on writes for testing retries.
func NewHandler(store *Store, failRate float64) http.Handler {
	mux := http.NewServeMux()

	mux.HandleFunc("GET /health", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, http.StatusOK, map[string]string{"status": "ok"})
	})

	mux.HandleFunc("GET /api/issues", func(w http.ResponseWriter, r *http.Request) {
		since, err := strconv.ParseInt(r.URL.Query().Get("since"), 10, 64)
		if err != nil || since < 0 {
			since = 0
		}
		writeJSON(w, http.StatusOK, store.ChangesSince(since))
	})

	mux.HandleFunc("PUT /api/issues/{id}", func(w http.ResponseWriter, r *http.Request) {
		if failRate > 0 && rand.Float64() < failRate {
			writeError(w, http.StatusServiceUnavailable, "injected failure")
			return
		}
		var in Issue
		if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 64<<10)).Decode(&in); err != nil {
			writeError(w, http.StatusBadRequest, "malformed JSON")
			return
		}
		if msg := validate(in, r.PathValue("id")); msg != "" {
			writeError(w, http.StatusUnprocessableEntity, msg)
			return
		}
		writeJSON(w, http.StatusOK, store.Put(in))
	})

	mux.HandleFunc("DELETE /api/issues/{id}", func(w http.ResponseWriter, r *http.Request) {
		if failRate > 0 && rand.Float64() < failRate {
			writeError(w, http.StatusServiceUnavailable, "injected failure")
			return
		}
		updatedAt, err := strconv.ParseInt(r.URL.Query().Get("updatedAt"), 10, 64)
		if err != nil || updatedAt <= 0 {
			writeError(w, http.StatusBadRequest, "updatedAt query parameter is required")
			return
		}
		writeJSON(w, http.StatusOK, store.Delete(r.PathValue("id"), updatedAt))
	})

	return logRequests(mux)
}

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

func writeError(w http.ResponseWriter, code int, msg string) {
	writeJSON(w, code, map[string]string{"error": msg})
}

type statusRecorder struct {
	http.ResponseWriter
	status int
}

func (r *statusRecorder) WriteHeader(code int) {
	r.status = code
	r.ResponseWriter.WriteHeader(code)
}

func logRequests(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		rec := &statusRecorder{ResponseWriter: w, status: http.StatusOK}
		next.ServeHTTP(rec, r)
		log.Printf("%s %s -> %d", r.Method, r.URL.RequestURI(), rec.status)
	})
}

func main() {
	addr := flag.String("addr", ":8080", "listen address")
	data := flag.String("data", "issues.json", "file to persist issues in (empty for memory only)")
	failRate := flag.Float64("fail-rate", 0, "fraction of writes to fail with 503 (for testing retries)")
	flag.Parse()

	store, err := NewStore(*data)
	if err != nil {
		log.Fatalf("load %s: %v", *data, err)
	}
	log.Printf("bug tracker sync server on %s (fail-rate %.2f)", *addr, *failRate)
	log.Fatal(http.ListenAndServe(*addr, NewHandler(store, *failRate)))
}
