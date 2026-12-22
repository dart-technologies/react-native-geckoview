import { spawn, execSync } from 'child_process';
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
    // A listener that already answers is NEVER reused: it serves fixture
    // content frozen at its own spawn time, so any edit since silently
    // never reaches the device — and the cascade is self-perpetuating
    // (fresh child dies on EADDRINUSE, pidfile points at a corpse,
    // teardown kills the corpse, the zombie survives). Port 8799 is the
    // harness's by contract on a dedicated worker, so a stale listener is
    // killed by port and respawned — fixture freshness is load-bearing
    // correctness, not hygiene. This cost hours of confounded
    // establishment-flake analysis before it was diagnosed.
    if (await probe()) {
        try {
            const out = execSync(`lsof -nP -tiTCP:${PORT} -sTCP:LISTEN`).toString().trim();
            for (const pid of out.split('\n')) {
                const n = parseInt(pid, 10);
                if (!Number.isNaN(n)) process.kill(n);
            }
            // Wait for the port to actually release before spawning.
            const deadline = Date.now() + 3000;
            while (await probe()) {
                if (Date.now() > deadline) throw new Error('stale test server listener would not die');
                await new Promise((r) => setTimeout(r, 150));
            }
        } catch (e) {
            if (e instanceof Error && e.message.includes('would not die')) throw e;
            // lsof found nothing (race with a dying process) — probe was
            // a false positive or the listener is already gone.
        }
    }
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
