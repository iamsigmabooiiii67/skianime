# Account pairing

Both devices use TLS to api.banime.top. The receiver creates a fresh P-256 key and an eight-digit code. A sender claims the code with its own fresh public key. Each device independently calculates a six-digit security number from SHA-256 of `id|receiverSPKI|senderSPKI` (unsigned first four bytes modulo 1,000,000). Users compare the number, approve on the receiver, then send on the phone.

ECDH derives a shared secret. HKDF-SHA256 uses the session id as salt and `skianime-pair-v1` as info to derive a 256-bit AES key. AES-GCM uses a fresh 12-byte nonce and `id|challenge` as authenticated data. The encrypted versioned payload contains selected access tokens, refresh tokens and expiry times. The receiver validates all account sessions and commits them together only if account versions still match the versions captured before pairing. A disconnect or new login prevents a stale import.

The server stores public keys, SHA-256 hashes of separate random 256-bit receiver and sender secrets, approval state, and ciphertext in memory. It cannot decrypt account tokens. Codes expire after three minutes, allow one claim, and require independent receiver approval. Ciphertext is delivered once. Lost delivery requires a new code. Restarting the service discards all pairings.

Create is limited to six attempts per minute per address, claim to five, and authenticated operations to 240. At most 256 pairings and 5,000 rate-limit entries are held. Invalid secret/role, expired, denied and replayed requests return a generic error. Credentials and public pairing codes are never logged. User-Agent checks identify the app version and provide no authority to approve or retrieve a transfer.

Receive and send secrets travel in Authorization headers. Account tokens stay inside ciphertext and are never put in URLs. Account storage remains encrypted with the destination device's Android Keystore key. A server compromise can deny service or attempt key substitution; comparing the independently calculated security number detects substitution.
