//! Shared HTTP and TLS setup for the clients every provider builds.

#[cfg(target_os = "android")]
pub mod android_dns;
pub mod tls;

/// Opens a TCP connection using the Android IPv4-first resolver where required.
pub async fn connect_tcp(host: &str, port: u16) -> std::io::Result<tokio::net::TcpStream> {
    #[cfg(not(target_os = "android"))]
    {
        tokio::net::TcpStream::connect((host, port)).await
    }
    #[cfg(target_os = "android")]
    {
        let host = host.to_owned();
        let addrs = tokio::task::spawn_blocking(move || android_dns::lookup_with_port(&host, port))
            .await
            .map_err(std::io::Error::other)??;
        let mut last_error = None;
        for addr in addrs {
            match tokio::net::TcpStream::connect(addr).await {
                Ok(stream) => return Ok(stream),
                Err(error) => last_error = Some(error),
            }
        }
        Err(last_error.unwrap_or_else(|| {
            std::io::Error::new(
                std::io::ErrorKind::NotFound,
                "the resolver returned no address",
            )
        }))
    }
}
