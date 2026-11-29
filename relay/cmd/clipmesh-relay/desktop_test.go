package main

import (
	"io"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestDesktopSessionEndsWhenOwnerPipeCloses(t *testing.T) {
	s := newServer(filepath.Join(t.TempDir(), "accounts.json"))
	reader, writer := io.Pipe()
	go func() {
		_, _ = io.WriteString(writer, `{"owner":"desktop-test","token":"01234567890123456789012345678901"}`+"\n")
	}()
	closed, err := attachDesktopSession(reader, s)
	if err != nil {
		t.Fatal(err)
	}
	if s.tokens["01234567890123456789012345678901"] != "desktop-test" {
		t.Fatal("desktop token not registered")
	}
	select {
	case <-closed:
		t.Fatal("live owner treated as closed")
	default:
	}
	_ = writer.Close()
	select {
	case <-closed:
	case <-time.After(time.Second):
		t.Fatal("relay did not observe owner exit")
	}
}

func TestDesktopSessionRejectsInvalidBootstrap(t *testing.T) {
	for _, raw := range []string{"", "{}\n", `{"owner":"desktop-test","token":"short"}` + "\n", strings.Repeat("x", 9000)} {
		s := newServer(filepath.Join(t.TempDir(), "accounts.json"))
		if _, err := attachDesktopSession(strings.NewReader(raw), s); err == nil {
			t.Fatal("invalid desktop bootstrap accepted")
		}
	}
}
