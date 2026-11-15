// SPDX-License-Identifier: GPL-2.0-or-later

//go:build tools

// Keeps gobind (the generator behind gomobile bind) pinned in go.mod and go.sum. The build runs it
// on the packages in GoBindings (tunnel/golib/build.gradle.kts), and its generated package main
// (with func main) is compiled together with the files here into libgojni.so.
package main

import (
	_ "github.com/netbirdio/netbird/client/android"
	_ "github.com/tailscale/tailscale-android/libtailscale"
	_ "golang.org/x/mobile/cmd/gobind"
)
