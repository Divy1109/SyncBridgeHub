module.exports = {
  forbidden: [
    {
      name: "no-test-or-server-imports",
      severity: "error",
      from: { path: "^(web/src|shared)" },
      to: { path: "^(fixtures|e2e|bff)" },
    },
    {
      name: "erp-is-independent",
      severity: "error",
      from: { path: "^web/src/erp" },
      to: { path: "^web/src/(hub|playground)" },
    },
    {
      name: "hub-is-independent",
      severity: "error",
      from: { path: "^web/src/hub" },
      to: { path: "^web/src/(erp|playground)" },
    },
    {
      name: "shared-has-no-app",
      severity: "error",
      from: { path: "^shared" },
      to: { path: "^web/" },
    },
  ],
  options: {
    tsConfig: { fileName: "tsconfig.json" },
    doNotFollow: { path: "node_modules" },
  },
};
