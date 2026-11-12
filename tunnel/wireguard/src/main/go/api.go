// SPDX-License-Identifier: GPL-2.0-or-later
//
// libwg-go: wireguard-go (MIT) as a JNI library for WgNative.kt. Each tunnel reads and writes
// either the VpnService tun or, when the packet filter runs, one end of a datagram socketpair.

package main

// #cgo LDFLAGS: -llog
// #include <stdlib.h>
// #include <android/log.h>
import "C"

import (
	"crypto/rand"
	"encoding/base64"
	"fmt"
	"math"
	"sync"
	"unsafe"

	"golang.org/x/crypto/curve25519"
	"golang.org/x/sys/unix"
	"golang.zx2c4.com/wireguard/conn"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun"
)

var logTag = C.CString("WireGuard")

type logWriter C.int

func (l logWriter) Printf(format string, args ...any) {
	message := C.CString(fmt.Sprintf(format, args...))
	C.__android_log_write(C.int(l), logTag, message)
	C.free(unsafe.Pointer(message))
}

var (
	mu      sync.Mutex
	tunnels = map[int32]*device.Device{}
)

//export wgTurnOn
func wgTurnOn(fd int32, mtu int32, settings string) int32 {
	logger := &device.Logger{
		Verbosef: logWriter(C.ANDROID_LOG_DEBUG).Printf,
		Errorf:   logWriter(C.ANDROID_LOG_ERROR).Printf,
	}
	var stat unix.Stat_t
	if err := unix.Fstat(int(fd), &stat); err != nil {
		logger.Errorf("fstat: %v", err)
		unix.Close(int(fd))
		return -1
	}
	var dev tun.Device
	var err error
	if stat.Mode&unix.S_IFMT == unix.S_IFSOCK {
		dev, err = newSocketTun(int(fd), int(mtu))
	} else {
		dev, _, err = tun.CreateUnmonitoredTUNFromFD(int(fd))
	}
	if err != nil {
		logger.Errorf("tun: %v", err)
		unix.Close(int(fd))
		return -1
	}
	wg := device.NewDevice(dev, conn.NewStdNetBind(), logger)
	if err := wg.IpcSet(settings); err != nil {
		logger.Errorf("configuration: %v", err)
		wg.Close()
		return -1
	}
	wg.DisableSomeRoamingForBrokenMobileSemantics()
	if err := wg.Up(); err != nil {
		logger.Errorf("up: %v", err)
		wg.Close()
		return -1
	}

	mu.Lock()
	defer mu.Unlock()
	for handle := int32(0); handle < math.MaxInt32; handle++ {
		if _, used := tunnels[handle]; !used {
			tunnels[handle] = wg
			return handle
		}
	}
	wg.Close()
	return -1
}

func take(handle int32) *device.Device {
	mu.Lock()
	defer mu.Unlock()
	wg := tunnels[handle]
	delete(tunnels, handle)
	return wg
}

func find(handle int32) *device.Device {
	mu.Lock()
	defer mu.Unlock()
	return tunnels[handle]
}

//export wgTurnOff
func wgTurnOff(handle int32) {
	if wg := take(handle); wg != nil {
		wg.Close()
	}
}

func socketFd(handle int32, v6 bool) int32 {
	wg := find(handle)
	if wg == nil {
		return -1
	}
	bind, ok := wg.Bind().(conn.PeekLookAtSocketFd)
	if !ok {
		return -1
	}
	var fd int
	var err error
	if v6 {
		fd, err = bind.PeekLookAtSocketFd6()
	} else {
		fd, err = bind.PeekLookAtSocketFd4()
	}
	if err != nil {
		return -1
	}
	return int32(fd)
}

//export wgGetSocketV4
func wgGetSocketV4(handle int32) int32 { return socketFd(handle, false) }

//export wgGetSocketV6
func wgGetSocketV6(handle int32) int32 { return socketFd(handle, true) }

// wgGetConfig returns the UAPI state (handshakes, counters); the caller frees it.
//
//export wgGetConfig
func wgGetConfig(handle int32) *C.char {
	wg := find(handle)
	if wg == nil {
		return nil
	}
	config, err := wg.IpcGet()
	if err != nil {
		return nil
	}
	return C.CString(config)
}

// wgGeneratePrivateKey returns a new base64 private key; the caller frees it.
//
//export wgGeneratePrivateKey
func wgGeneratePrivateKey() *C.char {
	var key [32]byte
	if _, err := rand.Read(key[:]); err != nil {
		return nil
	}
	key[0] &= 248
	key[31] = (key[31] & 127) | 64
	return C.CString(base64.StdEncoding.EncodeToString(key[:]))
}

// wgPublicKey derives the base64 public key of a base64 private key, or returns NULL if the key
// is not 32 bytes of base64; the caller frees it.
//
//export wgPublicKey
func wgPublicKey(privateKey string) *C.char {
	private, err := base64.StdEncoding.DecodeString(privateKey)
	if err != nil || len(private) != 32 {
		return nil
	}
	public, err := curve25519.X25519(private, curve25519.Basepoint)
	if err != nil {
		return nil
	}
	return C.CString(base64.StdEncoding.EncodeToString(public))
}

func main() {}
