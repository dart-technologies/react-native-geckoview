// Babel root config for the monorepo-wide jest run (example/package.json sets
// jest rootDir to the repo root so coverage can instrument library sources,
// which jest cannot do for files outside rootDir). The library build itself is
// pure tsc and never reads this file. The preset resolves through the example
// workspace, which is the only place @react-native/babel-preset is installed.
module.exports = {
    presets: [require.resolve('@react-native/babel-preset', { paths: [`${__dirname}/example`] })],
};
