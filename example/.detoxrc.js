/** @type {Detox.DetoxConfig} */
module.exports = {
    testRunner: {
        args: {
            $0: 'jest',
            config: 'e2e/jest.config.js',
        },
        jest: {
            setupTimeout: 120000,
        },
    },
    artifacts: {
        rootDir: 'artifacts',
        plugins: {
            // Failure-forensics economics: screenshots + hierarchy captured
            // automatically, kept only for failed tests — every oracle
            // investigation in the v0.7.0 matrix cost manual reproduction
            // cycles because failure-time state evaporated. Video stays off:
            // expensive on software-rendered emulators, marginal over
            // stills+XML for the flake classes these lanes actually hit.
            screenshot: {
                enabled: true,
                shouldTakeAutomaticSnapshots: true,
                keepOnlyFailedTestsArtifacts: true,
            },
            uiHierarchy: {
                enabled: true,
                keepOnlyFailedTestsArtifacts: true,
            },
            log: {
                enabled: false,
            },
            video: {
                enabled: false,
            },
            instruments: {
                enabled: false,
            },
        },
    },
    apps: {
        'android.debug': {
            type: 'android.apk',
            binaryPath: 'android/app/build/outputs/apk/debug/app-debug.apk',
            build: 'cd android && ./gradlew assembleDebug assembleAndroidTest -DtestBuildType=debug',
            reversePorts: [8081],
        },
        'android.release': {
            type: 'android.apk',
            binaryPath: 'android/app/build/outputs/apk/release/app-release.apk',
            build: 'cd android && ./gradlew assembleRelease assembleAndroidTest -DtestBuildType=release',
        },
    },
    devices: {
        emulator: {
            type: 'android.emulator',
            device: {
                avdName: process.env.CI ? 'test' : 'Automotive_1408p_landscape_with_Google_Play',
            },
        },
        attached: {
            type: 'android.attached',
            device: {
                adbName: '.*',
            },
        },
    },
    configurations: {
        'android.emu.debug': {
            device: 'emulator',
            app: 'android.debug',
        },
        'android.emu.release': {
            device: 'emulator',
            app: 'android.release',
        },
        'android.att.debug': {
            device: 'attached',
            app: 'android.debug',
        },
        'android.att.release': {
            device: 'attached',
            app: 'android.release',
        },
    },
};
