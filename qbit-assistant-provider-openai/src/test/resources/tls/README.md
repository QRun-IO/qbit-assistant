# Test-only TLS identities

`OpenAiTlsTest` uses the current JDK's `keytool` to create a root and a leaf certificate in a JUnit temporary directory. Both expire in two days. The test server has a DNS name for `localhost` so the existing IP address mismatch case still exercises hostname verification. The test loads the server identity and public root into memory. JUnit removes the temporary stores. No key store, CA file or environment setting is required from the developer.
