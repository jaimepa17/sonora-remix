//! One TLS setup for every HTTP client that takes it.
//!
//! reqwest builds a fresh certificate verifier for each client, and on Linux that reads and
//! parses the whole system root store each time. A client from [`client`] or [`preconfigure`]
//! shares one verifier instead. It reads the store once, on the first handshake that needs it,
//! rather than on whichever thread builds the client.
//!
//! Android builds the verifier from the compiled-in Mozilla roots: the platform verifier's Java
//! revocation check fetches and parses CRLs, which exhausts the app's small Java heap.

use std::fmt;
use std::sync::{Arc, LazyLock, OnceLock};

use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::crypto::CryptoProvider;
use rustls::pki_types::{CertificateDer, ServerName, UnixTime};
use rustls::{ClientConfig, DigitallySignedStruct, SignatureScheme};
#[cfg(not(target_os = "android"))]
use rustls_platform_verifier::Verifier;

/// The setup reqwest would build for a client with its defaults, around the shared verifier.
/// `None` when the crypto provider refused it, which leaves clients to reqwest's own setup.
static CONFIG: LazyLock<Option<ClientConfig>> = LazyLock::new(config);

/// The plain client behind [`client`].
static CLIENT: LazyLock<reqwest::Client> = LazyLock::new(|| {
    preconfigure(reqwest::Client::builder())
        .build()
        .unwrap_or_default()
});

/// The certificate verifier, made the first time a handshake needs it.
struct Roots {
    provider: Arc<CryptoProvider>,
    verifier: OnceLock<Result<Arc<dyn ServerCertVerifier>, rustls::Error>>,
}

/// A client with reqwest's defaults and the shared verifier. Clones share one connection pool,
/// so a caller that wants its own timeout sets it on each request.
pub fn client() -> reqwest::Client {
    CLIENT.clone()
}

/// Hands `builder` the shared TLS setup. It offers HTTP/2 and HTTP/1.1 the way reqwest does by
/// default, so a builder held to HTTP/1 must not take it.
pub fn preconfigure(builder: reqwest::ClientBuilder) -> reqwest::ClientBuilder {
    match CONFIG.as_ref() {
        Some(config) => builder.use_preconfigured_tls(config.clone()),
        None => builder,
    }
}

/// The shared `rustls` client configuration backed by the certificate verifier.
pub fn client_config() -> Option<ClientConfig> {
    CONFIG.clone()
}

impl Roots {
    fn verifier(&self) -> Result<Arc<dyn ServerCertVerifier>, rustls::Error> {
        self.verifier
            .get_or_init(|| platform_verifier(self.provider.clone()))
            .clone()
    }
}

/// Builds the verifier for the target.
///
/// Android uses the compiled-in Mozilla roots instead of the platform verifier: the Kotlin
/// verifier downloads and parses CRLs on every handshake, which does not fit in the app's Java
/// heap. Desktop keeps the platform verifier and its system trust store.
#[cfg(target_os = "android")]
fn platform_verifier(
    provider: Arc<CryptoProvider>,
) -> Result<Arc<dyn ServerCertVerifier>, rustls::Error> {
    let roots = rustls::RootCertStore::from_iter(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
    rustls::client::WebPkiServerVerifier::builder_with_provider(Arc::new(roots), provider)
        .build()
        .map(|verifier| verifier as Arc<dyn ServerCertVerifier>)
        .map_err(|error| {
            rustls::Error::General(format!(
                "tls: cannot build the Android root verifier: {error}"
            ))
        })
}

#[cfg(not(target_os = "android"))]
fn platform_verifier(
    provider: Arc<CryptoProvider>,
) -> Result<Arc<dyn ServerCertVerifier>, rustls::Error> {
    Ok(Arc::new(Verifier::new(provider)?))
}

impl fmt::Debug for Roots {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Roots").finish_non_exhaustive()
    }
}

impl ServerCertVerifier for Roots {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        intermediates: &[CertificateDer<'_>],
        server_name: &ServerName<'_>,
        ocsp_response: &[u8],
        now: UnixTime,
    ) -> Result<ServerCertVerified, rustls::Error> {
        self.verifier()?.verify_server_cert(
            end_entity,
            intermediates,
            server_name,
            ocsp_response,
            now,
        )
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        self.verifier()?.verify_tls12_signature(message, cert, dss)
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        self.verifier()?.verify_tls13_signature(message, cert, dss)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        match self.verifier() {
            Ok(verifier) => verifier.supported_verify_schemes(),
            Err(_) => self
                .provider
                .signature_verification_algorithms
                .supported_schemes(),
        }
    }
}

/// Builds the shared setup with the crypto provider the app installed, or ring when none is.
fn config() -> Option<ClientConfig> {
    let provider = CryptoProvider::get_default()
        .cloned()
        .unwrap_or_else(|| Arc::new(rustls::crypto::ring::default_provider()));
    let roots = Arc::new(Roots {
        provider: provider.clone(),
        verifier: OnceLock::new(),
    });
    let mut config = ClientConfig::builder_with_provider(provider)
        .with_protocol_versions(rustls::ALL_VERSIONS)
        .inspect_err(|error| log::warn!("tls: cannot share one tls setup: {error}"))
        .ok()?
        .dangerous()
        .with_custom_certificate_verifier(roots)
        .with_no_client_auth();
    config.alpn_protocols = vec![b"h2".to_vec(), b"http/1.1".to_vec()];
    Some(config)
}
