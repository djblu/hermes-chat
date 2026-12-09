package main

/*
#include <stdlib.h>
char *androidInterfaces(void);
void androidLoginURL(const char *url);
*/
import "C"

import (
	"errors"
	"net"
	"strconv"
	"strings"
	"unsafe"

	"tailscale.com/net/netmon"
)

func init() {
	notifyLoginURL = func(url string) {
		text := C.CString(url)
		defer C.free(unsafe.Pointer(text))
		C.androidLoginURL(text)
	}
	netmon.RegisterInterfaceGetter(func() ([]netmon.Interface, error) {
		snapshot := C.androidInterfaces()
		if snapshot == nil {
			return nil, errors.New("Android interface list unavailable")
		}
		defer C.free(unsafe.Pointer(snapshot))
		var interfaces []netmon.Interface
		for _, line := range strings.Split(C.GoString(snapshot), "\n") {
			fields := strings.Split(line, "\t")
			if len(fields) < 4 {
				continue
			}
			index, _ := strconv.Atoi(fields[0])
			mtu, _ := strconv.Atoi(fields[1])
			flags, _ := strconv.Atoi(fields[2])
			entry := netmon.Interface{
				Interface: &net.Interface{Index: index, MTU: mtu, Flags: net.Flags(flags), Name: fields[3]},
				AltAddrs:  []net.Addr{},
			}
			for _, address := range fields[4:] {
				ip, network, err := net.ParseCIDR(address)
				if err == nil {
					entry.AltAddrs = append(entry.AltAddrs, &net.IPNet{IP: ip, Mask: network.Mask})
				}
			}
			interfaces = append(interfaces, entry)
		}
		return interfaces, nil
	})
}
