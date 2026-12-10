//! Android DNS resolution that asks for IPv4 first.
//!
//! A phone with an IMS network beside its mobile data network can have IPv6 configured while
//! the data network is IPv4-only. The platform resolver then asks only for AAAA and the carrier
//! DNS answers NODATA, so `getaddrinfo` fails with `EAI_NODATA` even though the host has an A
//! record. Asking `AF_INET` first keeps the data path on the family the network can carry; a
//! network with no IPv4 answer falls back to the full lookup.

use std::ffi::{CStr, CString};
use std::io;
use std::net::{Ipv4Addr, Ipv6Addr, SocketAddr, SocketAddrV4, SocketAddrV6};

use reqwest::dns::{Addrs, Name, Resolve, Resolving};

/// Resolves names with `getaddrinfo(AF_INET)` and falls back to `AF_UNSPEC`.
#[derive(Debug, Default, Clone, Copy)]
pub struct Ipv4FirstResolver;

impl Resolve for Ipv4FirstResolver {
    fn resolve(&self, name: Name) -> Resolving {
        let host = name.as_str().to_owned();
        Box::pin(async move {
            let addresses = tokio::task::spawn_blocking(move || lookup(&host))
                .await
                .map_err(|error| -> BoxError { Box::new(error) })??;
            Ok(Box::new(addresses.into_iter()) as Addrs)
        })
    }
}

type BoxError = Box<dyn std::error::Error + Send + Sync>;

/// Resolves `host` with the IPv4-first lookup and stamps `port` onto each socket address.
pub(crate) fn lookup_with_port(host: &str, port: u16) -> io::Result<Vec<SocketAddr>> {
    let mut addrs = lookup(host)?;
    for addr in &mut addrs {
        addr.set_port(port);
    }
    Ok(addrs)
}

/// Looks the name up as IPv4, then as either family when the network has no A record.
fn lookup(host: &str) -> io::Result<Vec<SocketAddr>> {
    let ipv4 = resolve_family(host, libc::AF_INET).unwrap_or_default();
    if !ipv4.is_empty() {
        return Ok(ipv4);
    }
    resolve_family(host, libc::AF_UNSPEC)
}

/// Runs one `getaddrinfo` call and copies its addresses out before freeing the list.
fn resolve_family(host: &str, family: libc::c_int) -> io::Result<Vec<SocketAddr>> {
    let host = CString::new(host)
        .map_err(|_| io::Error::new(io::ErrorKind::InvalidInput, "DNS name contains a NUL"))?;
    let mut hints: libc::addrinfo = unsafe { std::mem::zeroed() };
    hints.ai_family = family;
    hints.ai_socktype = libc::SOCK_STREAM;

    let mut head: *mut libc::addrinfo = std::ptr::null_mut();
    let status = unsafe { libc::getaddrinfo(host.as_ptr(), std::ptr::null(), &hints, &mut head) };
    if status != 0 {
        return Err(io::Error::other(gai_message(status)));
    }

    let mut addresses = Vec::new();
    let mut current = head;
    // SAFETY: `head` is the list `getaddrinfo` allocated; every node stays valid until the
    // matching `freeaddrinfo` below, and `ai_addr` is checked before it is read.
    unsafe {
        while !current.is_null() {
            let info = &*current;
            if !info.ai_addr.is_null() {
                match info.ai_family {
                    libc::AF_INET => {
                        let sin = &*(info.ai_addr as *const libc::sockaddr_in);
                        let ip = Ipv4Addr::from(u32::from_be(sin.sin_addr.s_addr));
                        addresses.push(SocketAddr::V4(SocketAddrV4::new(ip, 0)));
                    }
                    libc::AF_INET6 => {
                        let sin6 = &*(info.ai_addr as *const libc::sockaddr_in6);
                        let ip = Ipv6Addr::from(sin6.sin6_addr.s6_addr);
                        addresses.push(SocketAddr::V6(SocketAddrV6::new(
                            ip,
                            0,
                            sin6.sin6_flowinfo,
                            sin6.sin6_scope_id,
                        )));
                    }
                    _ => {}
                }
            }
            current = info.ai_next;
        }
        libc::freeaddrinfo(head);
    }

    if addresses.is_empty() {
        return Err(io::Error::new(
            io::ErrorKind::NotFound,
            "the resolver returned no address",
        ));
    }
    Ok(addresses)
}

/// The platform's own text for a `getaddrinfo` status.
fn gai_message(status: libc::c_int) -> String {
    // SAFETY: `gai_strerror` returns a pointer to a static, NUL-terminated string.
    unsafe { CStr::from_ptr(libc::gai_strerror(status)) }
        .to_string_lossy()
        .into_owned()
}
