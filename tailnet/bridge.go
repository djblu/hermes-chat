package main

/*
#include <stdlib.h>
*/
import "C"

import (
	"context"
	"crypto/sha256"
	"crypto/subtle"
	"errors"
	"io"
	"net"
	"os"
	"path/filepath"
	"sync"
	"time"

	"tailscale.com/ipn"
	"tailscale.com/tsnet"
)

type tunnel struct {
	node     *tsnet.Server
	dial     func(context.Context, string) (net.Conn, error)
	listener net.Listener
	target   string
	key      [32]byte
	ctx      context.Context
	cancel   context.CancelFunc
}

var notifyLoginURL = func(string) {}

var pendingLogin struct {
	sync.Mutex
	cancel context.CancelFunc
}

//export cancelTunnelLogin
func cancelTunnelLogin() {
	pendingLogin.Lock()
	defer pendingLogin.Unlock()
	if pendingLogin.cancel != nil {
		pendingLogin.cancel()
	}
}

func watchLoginURL(ctx context.Context, node *tsnet.Server) {
	client, err := node.LocalClient()
	if err != nil {
		return
	}
	ticker := time.NewTicker(time.Second)
	defer ticker.Stop()
	previous := ""
	for ctx.Err() == nil {
		status, err := client.StatusWithoutPeers(ctx)
		if err == nil && status.AuthURL != "" && status.AuthURL != previous {
			previous = status.AuthURL
			notifyLoginURL(previous)
		}
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
	}
}

var errNotTailnet = errors.New("destination has no tailnet route")

var active struct {
	sync.Mutex
	tunnels map[int]*tunnel
}

func init() { active.tunnels = make(map[int]*tunnel) }

//export startTunnel
func startTunnel(directory, authKey, target, secret *C.char) C.int {
	dir := C.GoString(directory)
	if err := os.MkdirAll(dir, 0700); err != nil {
		return -1
	}
	// tsnet uses these on Android, where the process may have no writable HOME or TMPDIR.
	_ = os.Setenv("HOME", dir)
	_ = os.Setenv("TMPDIR", dir)
	_ = os.Setenv("TS_LOGS_DIR", filepath.Join(dir, "logs"))
	node := &tsnet.Server{
		Dir: dir, Hostname: "hermes-lan-chat", AuthKey: C.GoString(authKey),
		Logf: func(string, ...any) {}, UserLogf: func(string, ...any) {},
	}
	timeout := 35 * time.Second
	if node.AuthKey == "" {
		timeout = 3 * time.Minute
	}
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	pendingLogin.Lock()
	pendingLogin.cancel = cancel
	pendingLogin.Unlock()
	loginDone := make(chan struct{})
	go func() {
		defer close(loginDone)
		if node.AuthKey == "" {
			watchLoginURL(ctx, node)
		}
	}()
	_, err := node.Up(ctx)
	if err == nil {
		var clientErr error
		client, clientErr := node.LocalClient()
		if clientErr == nil {
			_, clientErr = client.EditPrefs(ctx, &ipn.MaskedPrefs{RouteAllSet: true, Prefs: ipn.Prefs{RouteAll: true}})
		}
		err = clientErr
	}
	cancelled := errors.Is(ctx.Err(), context.Canceled)
	cancel()
	<-loginDone
	pendingLogin.Lock()
	pendingLogin.cancel = nil
	pendingLogin.Unlock()
	if err != nil {
		_ = node.Close()
		if cancelled {
			return -3
		}
		return -2
	}
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		_ = node.Close()
		return -1
	}
	ctx, cancel = context.WithCancel(context.Background())
	t := &tunnel{
		node: node, listener: listener, target: C.GoString(target),
		dial: func(ctx context.Context, target string) (net.Conn, error) {
			dialer := node.Sys().Dialer.Get()
			destination, routed, err := dialer.UserDialPlan(ctx, "tcp", target)
			if err != nil {
				return nil, err
			}
			if !routed {
				return nil, errNotTailnet
			}
			return dialer.NetstackDialTCP(ctx, destination)
		},
		key: sha256.Sum256([]byte(C.GoString(secret))), ctx: ctx, cancel: cancel,
	}
	port := listener.Addr().(*net.TCPAddr).Port
	active.Lock()
	active.tunnels[port] = t
	active.Unlock()
	go t.serve()
	return C.int(port)
}

//export stopTunnel
func stopTunnel(port C.int) {
	active.Lock()
	t := active.tunnels[int(port)]
	delete(active.tunnels, int(port))
	active.Unlock()
	if t != nil {
		t.cancel()
		_ = t.listener.Close()
		_ = t.node.Close()
	}
}

func (t *tunnel) serve() {
	for {
		client, err := t.listener.Accept()
		if err != nil {
			return
		}
		go t.forward(client)
	}
}

func (t *tunnel) forward(client net.Conn) {
	defer client.Close()
	defer context.AfterFunc(t.ctx, func() { _ = client.Close() })()
	_ = client.SetDeadline(time.Now().Add(12 * time.Second))
	token := make([]byte, 64)
	if _, err := io.ReadFull(client, token); err != nil {
		return
	}
	key := sha256.Sum256(token)
	if subtle.ConstantTimeCompare(key[:], t.key[:]) != 1 {
		return
	}
	ctx, cancel := context.WithTimeout(t.ctx, 8*time.Second)
	peer, err := t.dial(ctx, t.target)
	cancel()
	if err != nil {
		return
	}
	defer peer.Close()
	if _, err := client.Write([]byte{1}); err != nil {
		return
	}
	_ = client.SetDeadline(time.Time{})
	done := make(chan struct{})
	go func() {
		_, _ = io.Copy(peer, client)
		if half, ok := peer.(interface{ CloseWrite() error }); ok {
			_ = half.CloseWrite()
		} else {
			_ = peer.Close()
		}
		close(done)
	}()
	_, _ = io.Copy(client, peer)
	_ = client.Close()
	_ = peer.Close()
	<-done
}

func main() {}
