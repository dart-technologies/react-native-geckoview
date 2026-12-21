/** @type {import('@jest/types').Config.InitialOptions} */
module.exports = {
    rootDir: '..',
    testMatch: ['<rootDir>/e2e/**/*.test.js', '<rootDir>/e2e/**/*.test.ts'],
    testTimeout: 120000,
    maxWorkers: 1,
    globalSetup: '<rootDir>/e2e/globalSetup.ts',
    globalTeardown: '<rootDir>/e2e/globalTeardown.ts',
    reporters: ['detox/runners/jest/reporter'],
    testEnvironment: 'detox/runners/jest/testEnvironment',
    verbose: true,
    transform: {
        '^.+\\.tsx?$': ['ts-jest', {
            tsconfig: 'e2e/tsconfig.json'
        }],
    },
};
