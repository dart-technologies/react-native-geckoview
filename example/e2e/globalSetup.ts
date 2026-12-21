import { spawn } from 'child_process';
import { writeFileSync, existsSync, unlinkSync } from 'fs';
import { join } from 'path';

const PIDFILE = join(__dirname, '.testserver.pid');
const PORT = 8799;

/**
 * Chained setup: bring up the hermetic origin as a detached child before
 * detox's own setup. jest runs globalSetup and globalTeardown in separate
 * node processes, so the server cannot be an in-process listener handed
 * over through global state — it is a child keyed by a pidfile instead.
 * A stale pidfile from a crashed run is cleaned up first.
 */
module.exports = async function globalSetup() {
    if (existsSync(PIDFILE)) {
        try {
            unlinkSync(PIDFILE);
        } catch {
            // best effort — a leftover file must not block the run
        }
    }
    async function probe(): Promise<boolean> {
        return new Promise((resolve) => {
            const req = require('http').get(`http://127.0.0.1:${PORT}/one`, (res: any) => {
                res.resume();
                resolve(true);
            });
            req.on('error', () => resolve(false));
            req.setTimeout(500, () => {
                req.destroy();
                resolve(false);
            });
        });
    }
    // A listener that already answers — one leaked by a crashed run, or a
    // manually started fixture — is reused rather than collided with: the
    // child would die on EADDRINUSE and the pidfile would point at a corpse.
    if (!(await probe())) {
        const serverScript = join(__dirname, 'testServerChild.js');
        const out = require('fs').openSync(join(__dirname, '.testserver.log'), 'w');
        const child = spawn(process.execPath, [serverScript], {
            detached: true,
            stdio: ['ignore', out, out],
        });
        if (!child.pid) throw new Error('test server child did not start');
        writeFileSync(PIDFILE, String(child.pid));
        child.unref();
        // Wait for the listener to accept before any suite navigates to it —
        // otherwise the first load races the bind and fast-fails exactly like
        // the external-origin flake this exists to remove.
        const deadline = Date.now() + 5000;
        while (!(await probe())) {
            if (Date.now() > deadline) throw new Error('test server never accepted connections');
            await new Promise((r) => setTimeout(r, 150));
        }
    }
    // eslint-disable-next-line @typescript-eslint/no-var-requires
    const detoxSetup = require('detox/runners/jest/globalSetup');
    await detoxSetup();
};
