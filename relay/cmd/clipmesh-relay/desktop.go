package main

import (
	"bufio"
	"encoding/json"
	"errors"
	"io"
	"strings"
)

// A desktop-owned relay receives its existing token through a private stdin pipe,
// never a command line, log, or LAN bootstrap endpoint. EOF means its owner exited.
func attachDesktopSession(input io.Reader, s *server) (<-chan struct{}, error) {
	scanner := bufio.NewScanner(input)
	scanner.Buffer(make([]byte, 4096), 8192)
	if !scanner.Scan() {
		return nil, errors.New("desktop bootstrap missing")
	}
	var session struct {
		Owner string `json:"owner"`
		Token string `json:"token"`
	}
	if json.Unmarshal(scanner.Bytes(), &session) != nil || !strings.HasPrefix(session.Owner, "desktop-") ||
		len(session.Owner) > 96 || len(session.Token) < 32 || len(session.Token) > 128 {
		return nil, errors.New("invalid desktop bootstrap")
	}
	s.tokens[session.Token] = session.Owner
	closed := make(chan struct{})
	go func() {
		for scanner.Scan() {
		}
		close(closed)
	}()
	return closed, nil
}
