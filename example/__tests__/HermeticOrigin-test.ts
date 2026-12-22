/**
 * Adversarial regression tests for the hermetic-origin autoplay grant
 * (review round 1): the grant must apply to the exact e2e fixture origin
 * and nothing else — a prefix match hands autoplay to any neighboring
 * service whose port or host shares the same leading digits.
 */

import { isHermeticE2EOrigin, HERMETIC_E2E_ORIGIN } from '../App';

jest.mock('react-native-safe-area-context', () => require('react-native-safe-area-context/jest/mock').default);

jest.mock('react-native-geckoview', () => {
    const React = require('react');
    return {
        __esModule: true,
        default: React.forwardRef((_props: any, _ref: any) => null),
    };
});

describe('isHermeticE2EOrigin', () => {
    it('matches the exact fixture origin', () => {
        // Positive control: the legitimate fixture traffic must still be
        // granted, or the e2e harness deadlocks behind the modal.
        expect(isHermeticE2EOrigin(HERMETIC_E2E_ORIGIN)).toBe(true);
        expect(isHermeticE2EOrigin(`${HERMETIC_E2E_ORIGIN}/media/video.html`)).toBe(true);
        expect(isHermeticE2EOrigin(`${HERMETIC_E2E_ORIGIN}/`)).toBe(true);
        expect(isHermeticE2EOrigin(`${HERMETIC_E2E_ORIGIN}?x=1`)).toBe(true);
        expect(isHermeticE2EOrigin(`${HERMETIC_E2E_ORIGIN}#frag`)).toBe(true);
    });

    it('rejects a neighboring port sharing the prefix', () => {
        // The finding's exact shape: 8799 is a strict prefix of 87990,
        // but that is a different service on the emulator host.
        expect(isHermeticE2EOrigin('http://10.0.2.2:87990/media')).toBe(false);
        expect(isHermeticE2EOrigin('http://10.0.2.2:87991/')).toBe(false);
    });

    it('rejects host suffixes that share the prefix', () => {
        expect(isHermeticE2EOrigin('http://10.0.2.2:8799.evil.example/')).toBe(false);
        expect(isHermeticE2EOrigin('http://10.0.2.2:8799attacker/')).toBe(false);
    });

    it('rejects other origins outright', () => {
        expect(isHermeticE2EOrigin('https://example.com/')).toBe(false);
        expect(isHermeticE2EOrigin('http://10.0.2.2/')).toBe(false);
        expect(isHermeticE2EOrigin('http://localhost:8799/')).toBe(false);
        expect(isHermeticE2EOrigin('')).toBe(false);
    });

    it('rejects scheme variation — the fixture is plain http', () => {
        expect(isHermeticE2EOrigin('https://10.0.2.2:8799/')).toBe(false);
    });
});
