package main

import (
	"bytes"
	"encoding/json"
	"io"
	"log"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strconv"
	"testing"
)

const id1 = "3f2b8c1e-9a4d-4e57-8b21-6c0d9e7f1a23"

func newServer(t *testing.T) *httptest.Server {
	t.Helper()
	log.SetOutput(io.Discard)
	store, _ := NewStore("")
	srv := httptest.NewServer(NewHandler(store, 0))
	t.Cleanup(srv.Close)
	return srv
}

func issue(title string, updatedAt int64) Issue {
	return Issue{ID: id1, Title: title, Priority: "HIGH", Status: "OPEN", CreatedAt: 1000, UpdatedAt: updatedAt}
}

func do(t *testing.T, method, url string, body any) (int, Issue) {
	t.Helper()
	var buf bytes.Buffer
	if body != nil {
		_ = json.NewEncoder(&buf).Encode(body)
	}
	req, _ := http.NewRequest(method, url, &buf)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var out Issue
	_ = json.NewDecoder(resp.Body).Decode(&out)
	return resp.StatusCode, out
}

func changes(t *testing.T, base string, since int64) changeSet {
	t.Helper()
	resp, err := http.Get(base + "/api/issues?since=" + strconv.FormatInt(since, 10))
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var cs changeSet
	_ = json.NewDecoder(resp.Body).Decode(&cs)
	return cs
}

func TestPutIsIdempotentAndAppearsInChanges(t *testing.T) {
	srv := newServer(t)
	url := srv.URL + "/api/issues/" + id1

	code, first := do(t, http.MethodPut, url, issue("Crash", 2000))
	_, again := do(t, http.MethodPut, url, issue("Crash", 2000)) // retried request

	if code != http.StatusOK || first.Title != "Crash" {
		t.Fatalf("got %d %+v", code, first)
	}
	if cs := changes(t, srv.URL, 0); len(cs.Issues) != 1 || cs.LatestRevision != again.Revision {
		t.Fatalf("retry created a duplicate or lost the revision: %+v", cs)
	}
}

func TestStaleWriteLosesAndServerCopyIsReturned(t *testing.T) {
	srv := newServer(t)
	url := srv.URL + "/api/issues/" + id1
	do(t, http.MethodPut, url, issue("Newer", 3000))

	_, kept := do(t, http.MethodPut, url, issue("Older", 2000))

	if kept.Title != "Newer" {
		t.Fatalf("stale write overwrote newer data: %+v", kept)
	}
}

func TestDeleteLeavesTombstoneForOtherDevices(t *testing.T) {
	srv := newServer(t)
	url := srv.URL + "/api/issues/" + id1
	_, created := do(t, http.MethodPut, url, issue("Dup", 2000))

	code, tomb := do(t, http.MethodDelete, url+"?updatedAt=4000", nil)
	cs := changes(t, srv.URL, created.Revision)

	if code != http.StatusOK || !tomb.Deleted {
		t.Fatalf("got %d %+v", code, tomb)
	}
	if len(cs.Issues) != 1 || !cs.Issues[0].Deleted {
		t.Fatalf("tombstone not in change feed: %+v", cs)
	}
}

func TestStaleDeleteLosesToNewerEdit(t *testing.T) {
	srv := newServer(t)
	url := srv.URL + "/api/issues/" + id1
	do(t, http.MethodPut, url, issue("Edited later", 5000))

	_, kept := do(t, http.MethodDelete, url+"?updatedAt=4000", nil)

	if kept.Deleted {
		t.Fatal("older delete removed a newer edit")
	}
}

func TestValidationRejectsBadInputWith422(t *testing.T) {
	srv := newServer(t)
	url := srv.URL + "/api/issues/" + id1

	code, _ := do(t, http.MethodPut, url, issue("  ", 2000))

	if code != http.StatusUnprocessableEntity {
		t.Fatalf("want 422, got %d", code)
	}
}

func TestStoreSurvivesRestart(t *testing.T) {
	path := filepath.Join(t.TempDir(), "issues.json")
	s1, _ := NewStore(path)
	s1.Put(issue("Persisted", 2000))

	s2, err := NewStore(path)
	if err != nil {
		t.Fatal(err)
	}
	if cs := s2.ChangesSince(0); len(cs.Issues) != 1 || cs.LatestRevision != 1 {
		t.Fatalf("not reloaded: %+v", cs)
	}
}
