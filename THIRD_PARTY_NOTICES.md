# Third-party notices

Andmore's [AGPL-3.0](LICENSE) covers the Andmore client source. Third-party software retains its upstream terms.

- Android's packaged PRoot and Alpine utilities: see the [PRoot preparation script](scripts/prepare_proot.py), [Alpine package lock with checksums](scripts/linux-tools.lock), and license texts in [scripts/linux-licenses](scripts/linux-licenses/). Recipes and source can be found in [Termux packages](https://github.com/termux/termux-packages) and [Alpine aports](https://gitlab.alpinelinux.org/alpine/aports).
- Android application dependencies are declared in [app/build.gradle.kts](app/build.gradle.kts); their own metadata and distribution carry their respective terms.
- The Windows Go client dependencies are recorded in [companion/go.mod](companion/go.mod) and [companion/go.sum](companion/go.sum). Microsoft Edge WebView2 Runtime is separate and subject to Microsoft's terms.

These pointers are an inventory, not a license-compliance certification or a replacement for redistribution notices required by upstream terms.
