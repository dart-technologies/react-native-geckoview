/**
 * Hermetic origin for e2e navigation coverage.
 *
 * External origins are a flake vector on this machine: pageStart fires and
 * the load then fast-fails (pageStop success=false within ~500ms — observed
 * for example.org deterministically and example.net intermittently on the
 * software-rendered emulator over Wi-Fi), and the app's error recovery then
 * reloads the fallback origin, canonicalizing the address bar away from the
 * URL under test. The emulator reaches the host at 10.0.2.2 with cleartext
 * already permitted by network_security_config.xml, so serving two trivial
 * pages locally removes DNS/TLS/CDN variance from navigation assertions
 * entirely. The listener is testServerChild.js, managed through the jest
 * global setup/teardown chain.
 */

export const TEST_ORIGIN = 'http://10.0.2.2:8799';
export const PAGE_ONE = `${TEST_ORIGIN}/one`;
export const PAGE_TWO = `${TEST_ORIGIN}/two`;
export const MEDIA_PAGE = `${TEST_ORIGIN}/media`;
export const LIVE_PAGE = `${TEST_ORIGIN}/live`;
