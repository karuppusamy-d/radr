# Security Policy

## Reporting a vulnerability

Do not open a public issue for a security problem. Report it privately through GitHub: open the repository's **Security** tab and choose **Report a vulnerability**. Include the affected component (phone app, watch app, `offline-valhalla`, region builder or backend), the version or commit, steps to reproduce and the impact you expect.

You should get an acknowledgement within 7 days. Please give the maintainer a reasonable time to release a fix before disclosing the issue publicly.

## Scope

In scope:

- The phone and watch apps, including the phone-to-watch Sidecar protocol.
- The `offline-valhalla` native library and its handling of untrusted region packs.
- The region builder pipeline and any backend code in this repository.
- Leaked credentials or keys in the repository or its history.

Out of scope:

- Unofficial builds and forks distributed by third parties.
- Vulnerabilities in third-party services such as Stadia Maps or Cloudflare; report those to the provider.

## Supported versions

Security fixes go into `main` and the latest official release.
