# Contributing to QBit Assistant

Start from [the develop branch](https://git.kof22.com/QRun-IO/qbit-assistant/src/branch/develop) on Gitea. Use a focused topic branch such as `fix/permission-check`. Discuss significant API or migration changes before implementation. [Report security issues privately](SECURITY.md).

## Build and test

Use Java 21, the repository wrapper and the package access described in the [README](README.md). On Windows, use `.\mvnw.cmd` for the wrapper.

```sh
./mvnw verify
```

Use the Maven wrapper from the root to run the module tests and coverage checks. For a tool change, test the serialized schema offered to the user, refusal under a restricted account, confirmation after permission loss and audit behavior. Keep the tests independent of paid services unless the reviewer has authorized a metered test. Report fixture tests and live provider evidence separately.

## Generated inputs and publishing

Run the [generated input checks](docs/security/fuzzing.md) with the extended budget before a minor or major release. Review the [assurance record](docs/security/assurance.json) and [OpenSSF enrollment status](docs/security/best-practices.md).

Gitea checks trusted pushes, runs the shared security jobs and applies CodeQL analysis. Development publishing waits for those gates. Protected version tags use the shared Maven release workflow, which verifies dependencies and rebuilds the artifacts for comparison. Verify repository protections, signed commits and all hosted checks before release.

## Submit a change

Follow [KofTwentyTwo standards](https://git.kof22.com/KofTwentyTwo/standards). Use Conventional Commits for commit subjects and pull request titles. Sign each commit and add the Developer Certificate of Origin (DCO) sign-off with `git commit -S -s`. Include the required model attribution for AI-assisted changes.

Open a Gitea pull request targeting `develop`. Explain the use case, compatibility, permission effects, migration or rollback needs and test results. Include regression coverage and corresponding documentation. Resolve review findings and new warnings. Verify the shared Maven workflow and all required checks on the current commit before merging. If CI cannot run a required service check, identify it explicitly and supply separate evidence for review.
