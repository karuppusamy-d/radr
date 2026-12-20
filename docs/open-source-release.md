# Release checks

Releases are cut with the flow in [release-process.md](release-process.md). Before running its final step, check:

- CI is green on the release pull request; it runs the tests, lint and a gitleaks scan of the full history. Review any new gitleaks finding before adding it to `.gitleaksignore`.
- Verify that release APKs contain no development credentials and include the [Noto Sans license](../app/src/main/assets/glyphs/OFL.txt).
- Check the [attribution requirements](attribution-and-licensing.md) and the reporting link in [SECURITY.md](../SECURITY.md).
- Verify the application ID, signing certificate and distribution flavor before publishing a signed build.
