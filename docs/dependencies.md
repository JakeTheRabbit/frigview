# Known problems in the libraries

**Nothing known is wrong with the libraries in the app.** Checked 30 December 2026, after the upgrade to Guava 33.7.2-android, the Android Gradle Plugin 8.10.1 and Kotlin 2.2.21, against [OSV](https://osv.dev), the public vulnerability database. The tools that build the app have 51 published advisories, listed below.

| Where | Libraries checked | Advisories |
| --- | --- | --- |
| In the release app (`releaseRuntimeClasspath`) | 134 | **None** |
| In the build tools (`classpath` of the root project) | 150 | 50 |
| Only for compiling and testing | 20 | None |
| Named by Gradle but not on this computer, so checked by name and version only | 22 | 2, one of them also in the row above |

**How:** the names and versions are the ones Gradle itself settled on. The first two lists match Gradle's own `dependencies` and `buildEnvironment` reports exactly. To see that the check works, Guava 33.3.1-android was asked for as well, and its advisory came back.

## In the app

Media3 1.5.1 asks for Guava 33.3.1-android, which has [GHSA-xxph-c9ww-hj94](https://github.com/google/guava/security/advisories/GHSA-xxph-c9ww-hj94) / CVE-2026-102554, rated high: crafted data can make an app use up all memory. `app/build.gradle.kts` therefore asks for 33.7.2-android, the first version with the fix. A newer Media3 may bring it by itself, and then the extra line can go.

**Still to do:** play live, recorded and RTSP video once on a device, because Media3 1.5.1 was made with the older Guava.

## Only on the computer that builds it

None of these are in the release app. The affected versions come with the Android Gradle Plugin 8.10.1 and Kotlin 2.2.21.

| Library | Version | Advisories | Fixed in |
| --- | --- | --- | --- |
| Netty (6 parts) | 4.1.110 | 37: one critical, 15 high, 21 lower | 4.1.137 |
| Bouncy Castle (2 parts) | 1.79 | 7: two critical, three high, two lower | 1.85 |
| Commons Compress | 1.21 | 2, both medium | 1.26.0 |
| jose4j | 0.9.5 | 1, high | 0.9.6 |
| JDOM | 2.0.6 | 1, high | 2.0.6.1 |
| Guava, the build tools' own copy | 33.3.1-jre | 1, high | 33.7.2 |
| Kotlin Gradle plugin | 2.2.21 | 1, medium | 2.4.20-Beta1, no finished version named |
| Bouncy Castle (2 parts), for Kotlin's own publishing tools, not on this computer | 1.80 | 2, one of them counted above | 1.84 |

They matter if someone can feed crafted files or network traffic to the build. A build tool that was taken over could also change the app it builds. Until a newer Android Gradle Plugin brings newer versions, build only from code you trust, and don't use a shared Gradle build cache.

## Not checked, or not certain

- **What the 22 missing libraries bring in themselves.** Most are for Google's newer test runner. Gradle doesn't list any of them for the release app.
- **Tools downloaded outside those lists:** the Android SDK, the JDK, Gradle itself, and the actions in `.github/workflows`.
- **Code copied into a library** under another name wouldn't show up by name and version.
- **Android's own code** on the phone, such as its video decoders and TLS, gets its fixes from the phone's maker.
- OSV only knows published problems, and more are found every week. Check again just before the release.
