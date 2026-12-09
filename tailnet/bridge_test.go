package main

import (
	"context"
	"crypto/sha256"
	"io"
	"net"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func TestForwardAuthenticatesBeforeDialAndRelaysBytes(t *testing.T) {
	const request = "GET /api/sessions HTTP/1.1\r\n\r\n"
	const response = "HTTP/1.1 200 OK\r\n\r\n"
	secret := strings.Repeat("a", 64)
	var dialed atomic.Int32
	tun := &tunnel{
		target: "hermes.example:9119", key: sha256.Sum256([]byte(secret)), ctx: context.Background(),
		dial: func(_ context.Context, target string) (net.Conn, error) {
			dialed.Add(1)
			if target != "hermes.example:9119" {
				t.Errorf("unexpected dial target %q", target)
			}
			proxy, server := net.Pipe()
			go func() {
				defer server.Close()
				buffer := make([]byte, len(request))
				if _, err := io.ReadFull(server, buffer); err != nil || string(buffer) != request {
					t.Errorf("received %q, error %v", buffer, err)
					return
				}
				_, _ = io.WriteString(server, response)
			}()
			return proxy, nil
		},
	}
	bad, incoming := net.Pipe()
	_ = bad.SetDeadline(time.Now().Add(time.Second))
	go tun.forward(incoming)
	_, _ = io.WriteString(bad, strings.Repeat("b", 64))
	if _, err := bad.Read(make([]byte, 1)); err != io.EOF || dialed.Load() != 0 {
		t.Fatalf("bad handshake reached target, read error %v, dials %d", err, dialed.Load())
	}
	_ = bad.Close()

	good, incoming := net.Pipe()
	defer good.Close()
	_ = good.SetDeadline(time.Now().Add(time.Second))
	go tun.forward(incoming)
	if _, err := io.WriteString(good, secret); err != nil {
		t.Fatal(err)
	}
	ack := make([]byte, 1)
	if _, err := io.ReadFull(good, ack); err != nil || ack[0] != 1 {
		t.Fatalf("ack %v, error %v", ack, err)
	}
	if _, err := io.WriteString(good, request); err != nil {
		t.Fatal(err)
	}
	result, err := io.ReadAll(good)
	if err != nil || string(result) != response {
		t.Fatalf("received %q, error %v", result, err)
	}
}
