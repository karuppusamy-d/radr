# Release checks

- Run the tests and lint checks in [CONTRIBUTING.md](../CONTRIBUTING.md). Scan the release history with `gitleaks git .` and review any findings.
- Verify that release APKs contain no development credentials and include the [Noto Sans license](../app/src/main/assets/glyphs/OFL.txt).
- Check the [attribution requirements](attribution-and-licensing.md) and the reporting link in [SECURITY.md](../SECURITY.md).
- Verify the application ID, signing certificate and distribution flavor before publishing a signed build.
