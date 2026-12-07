# emugo.koyu.space

The EmuGo! website: SvelteKit on Cloudflare Workers, in English and German (Paraglide), with the app's interface sounds and keyboard and gamepad navigation.

```sh
bun install
bun run dev      # local development
bun run check    # type checks
bun run deploy   # build and deploy to emugo.koyu.space
```

- Text lives in `messages/en.json` and `messages/de.json`. The language comes from the `PARAGLIDE_LOCALE` cookie, then the browser's language, then English; URLs carry no locale.
- Screenshots are in `static/shots/`: `en-*` and `de-*` for interface screens, `game-*` for gameplay shown in both languages.
- `/download/apk` redirects to the newest release's `EmuGo-<version>.apk` on GitHub.
- Sounds are rendered in `src/lib/sounds.svelte.ts` with the same tones as the app's `Sounds.java`.
