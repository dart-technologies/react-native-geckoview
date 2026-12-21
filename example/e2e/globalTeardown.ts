import { readFileSync, existsSync, unlinkSync } from 'fs';
import { join } from 'path';

const PIDFILE = join(__dirname, '.testserver.pid');

/**
 * Chained teardown: detox first, then the hermetic origin by pidfile.
 */
module.exports = async function globalTeardown() {
    // eslint-disable-next-line @typescript-eslint/no-var-requires
    const detoxTeardown = require('detox/runners/jest/globalTeardown');
    await detoxTeardown();
    if (existsSync(PIDFILE)) {
        try {
            const pid = parseInt(readFileSync(PIDFILE, 'utf8'), 10);
            if (!Number.isNaN(pid)) process.kill(pid);
        } catch {
            // already gone — nothing to do
        }
        try {
            unlinkSync(PIDFILE);
        } catch {
            // best effort
        }
    }
};
