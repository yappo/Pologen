# YappoLogs2 Contents Generator

yap*POLOG*s contents *GEN*erator

# Usage

```
$ ./gradlew shadowJar
$ java -jar ./build/libs/Pologen-1.0-SNAPSHOT-all.jar path/to/config.toml
$ java -jar ./build/libs/Pologen-1.0-SNAPSHOT-all.jar --config path/to/config.toml
```

## 記事を書く

Mac では Finder で **Pologen.command** をダブルクリックします。初回はブログの `config.toml` を選ぶと、既定のブラウザでブログが開きます。次回からは前回のブログを開きます。起動中はターミナルのウィンドウを開いたままにしてください。終了は Ctrl+C です。

ターミナルからはリポジトリの **`./pologen`** で同じ画面が開きます。カレントディレクトリに `config.toml` があればそれを優先します。別のブログを選ぶには `./pologen edit /path/to/config.toml` を使います。初回とソース更新時は自動ビルドするため、JDK 21 以降・Node.js と npm、および初回の依存取得にネット接続が必要です。ビルド済みの配布 jar からは `java -jar Pologen-1.0-SNAPSHOT-all.jar edit` でも起動できます。

1. **新しい記事** で下書きを作るか、ブログ内の記事を開いて **この記事を編集** を選びます。
2. タイトルと本文を書きます。本文では Markdown の見出し・太字・リンク・コードが入力に合わせて表示されます。画像は貼り付け・ドロップで挿入できます。**保存済み** になった下書きは、再起動して **下書き** から続きを開けます。
3. 編集画面を開くとプレビューも開きます。パソコンでは原稿とプレビューの境界を左右にドラッグして幅を調整できます。**プレビュー** を押すと原稿だけの表示に切り替わります。スマートフォンでは **編集に戻る** を押すと本文を書けます。**目次** の見出しを選ぶと、本文のその位置に移動できます。
4. **記事生成** を押すと、記事タイトルと生成先のパスを確認できます。新規記事は URL の日付（初期値は日本時間の当日）と記事名を指定します。たとえば `/2026/07/24/yappod-rfc10080-support` です。既存記事は元のパスを使います。**生成する** を選ぶと Markdown と画像を保存し、手元のサイトを再生成して記事を開きます。**キャンセル** で下書きの編集に戻れます。本番へのデプロイは既存の運用に従います。

下書きとプレビュー画像は通常、設定ファイルの隣の `.pologen/` に保存します。設定ファイルが公開ツリー内にある場合はホームディレクトリの `.pologen/` を使います。下書きの保存先には専用の `.gitignore` があり、新しい下書きや画像は通常の `git add` の対象から外れます。

下書きを捨てるには、ブログ画面の **下書き** を開き、対象の行で **削除** を選んで確認します。その下書きの原稿、貼り付けた画像、プレビュー用ファイルが削除されます。元の記事と反映済みの画像は残ります。

一覧や執筆画面の **設定** から、現在開いているブログの `config.toml` の全項目を編集できます。**保存して反映** でファイルを更新し、手元のサイトを再生成します。開いている記事やプレビューにも反映され、同じブログを開いている別の編集タブも更新されます。下書きの変更は記事の確認画面で **生成する** を選ぶと公開用の出力に含まれます。

ブログ画面の上部にある **ブログを再生成** を押すと、対象のブログ名を確認できます。**再生成する** を選ぶと、保存済みの記事から手元のページと RSS を更新します。Pologen のテンプレートを更新したときもここから反映できます。

隣の **差分** で、ブログの Git リポジトリにある変更を確認できます。未ステージ（未追跡ファイルを含む）とステージ済みを切り替え、ファイルを選ぶと、テキストは行ごとの追加・削除、画像は変更前と変更後を表示します。**更新** で最新の差分を読み込みます。

送るファイルを **このファイルをステージ** で選び、**ステージ済み** でコミットに含める内容を確認します。送信先のリモートとブランチを確認し、メッセージを入力して **コミットして push** を押します。手元に未送信のコミットがあれば一緒に送ります。push に失敗した場合はコミットが手元に残るので、原因を解消して **既存のコミットを push** から再送できます。

## Overview
Pologen turns a directory tree of Markdown posts into static HTML entry pages, a site index, and an RSS feed. The CLI expects the path to a TOML configuration file, and all configured paths are resolved relative to that file’s location.

## Configuration
Create a `config.toml` alongside your document root, for example:

```
[paths]
documentRoot = "htdocs"
indexHtml = "htdocs/index.html"
feedXml = "htdocs/feed.xml"

[site]
blogTopUrl = "https://blog.example.com/"
documentBaseUrl = "https://blog.example.com"
feedXmlUrl = "https://blog.example.com/feed.xml"
title = "Example Blog"
description = "Latest updates from Example"
language = "en"
faviconUrl = "/favicon.png"

[author]
name = "@example"
url = "https://social.example.com/example"
iconUrl = "https://cdn.example.com/icon.png"

[images]
thumbWidth = 480
fullMaxWidth = 1920
scaleMethod = "quality"
jpegQuality = 0.9

[ogp]
enabled = true
width = 1200
height = 630
backgroundColor = "#101827"
titleColor = "#FFFFFF"
bodyColor = "#E5E7EB"
accentColor = "#F97316"
fontPath = "/absolute/or/relative/path/to/fontfile.ttf"
authorIconPath = "/absolute/or/relative/path/to/author_icon.png"

[assets]
stylesheets = ["/assets/custom.css"]
scripts = ["/assets/custom.js"]

[templates]
directory = "templates"

[archive]
enabled = true
output = "archive/index.html"
url = "/archive/"

[tags]
enabled = true
output = "tags"
url = "/tags/"
relatedEntryCount = 3

[sidebar]
recentEntryCount = 10

[links]
"Docs" = "https://docs.example.com"
"Community Portal" = "https://community.example.com"
```

- `paths.documentRoot` points to the directory containing your posts, while `paths.indexHtml` and `paths.feedXml` define where the generated top page and RSS feed should be written (all relative to the configuration file).
- `site.blogTopUrl` and `site.documentBaseUrl` supply absolute links for the generated HTML; `site.feedXmlUrl`, `site.title`, `site.description`, `site.language`, and `site.faviconUrl` drive metadata injected into HTML and RSS.
- `author.*` configures the author info displayed on entry pages (name, profile link, and avatar).
- `assets.stylesheets` / `assets.scripts` append additional CSS/JS after the bundled assets under `site.documentBaseUrl`.
- `images.*` governs thumbnail/full-size resizing and JPEG quality; `scaleMethod` accepts `speed`, `balanced`, `quality`, `ultra_quality`, or `automatic`. Widths must be positive and `jpegQuality` must be between `0.0` and `1.0`. JPEG quality applies only to `.jpg` and `.jpeg` outputs.
- The bundled “Recent posts” card reads every item from `site.feedXmlUrl` (up to 30 entries in the generated feed). It shows a link to the blog index when the feed is unavailable. The editor reads the local `paths.feedXml` file.
- `sidebar.recentEntryCount` controls the `recentEntries` list available to custom templates. The `[links]` table is an insertion-order map rendered as external links in the sidebar (quote keys like `"Community Portal"` if they contain spaces).
- The `[ogp]` table enables/disables image generation and configures the canvas, colors, and optional font/author icon assets. If `enabled = false`, OGP rendering and meta tags are skipped entirely.
- `templates.directory` optionally selects a directory containing `entry.kte`, `index.kte`, and `feed.kte`. Relative paths resolve from `config.toml`; omitting the table keeps the bundled templates. Template files are trusted executable jte/Kotlin input.
- `[archive]` optionally emits a complete article archive grouped by month. `output` is relative to `paths.documentRoot`, while `url` is the public root-relative link shown on entry and index pages.
- `[tags]` optionally emits a tag index and one article list per tag. `output` is relative to `paths.documentRoot`, `url` is the public root-relative tag URL, and `relatedEntryCount` limits recommendations sharing the most tags.

## Styling Defaults
The generator copies the precompiled Tailwind CSS, daisyUI, and Typography styles and the bundled JavaScript into the document root’s `assets/` directory. For a document base URL ending in `/entry/`, pages load `/entry/assets/pologen.css` and `/entry/assets/pologen.js`. Custom assets are appended after these defaults.

To customize page structure, copy the bundled templates from `src/main/resources/templates` into the configured `templates.directory` and edit them together. `entry.kte`, `index.kte`, and `feed.kte` are always required; `archive.kte` is additionally required when the archive is enabled, and `tags.kte` plus `tag.kte` are required when tags are enabled. Generation fails before writing output when the directory or a required template is missing. Changing a custom template invalidates cached entry HTML.

## Image Handling
With `![説明](photo.png)`, the description appears below the image as a caption and also serves as its alt text. Use `![](photo.png)` for an image without a caption. In both cases, text on the next Markdown line starts below the image and its caption. You can wrap the image in a `<div style="max-width: 320px">` to limit its width. These rules also work with external image URLs.

For local JPEG, PNG, and GIF files, Pologen generates a thumbnail and a full-size image using the source format and extension, such as `photo-thumb.png` and `photo-full.png`. Clicking the thumbnail opens the full image. Unsupported formats such as WebP use the original image URL. Unchanged image sources are reused using SHA-256 fingerprints stored in `meta.toml`. Pologen does not delete artifacts generated by earlier versions. Local image references can use shared directories inside `paths.documentRoot`. Article discovery and image generation skip symbolic links and private Git or editor directories. Images that exceed the JVM’s processing budget keep their original Markdown URL.

## Custom Assets
If you need extra CSS or JS beyond the defaults, declare `[assets] stylesheets = ["..."]` or `scripts = ["..."]` in `config.toml`. Pologen keeps the bundled CSS and image-overlay/TOC helper and loads your assets afterwards.

## Sharing
Entry pages include an X share button that opens an X.com posting intent in a new tab. Web Share API and copy-link controls are not currently provided.

## Content Layout
Each post resides in its own directory beneath `paths.documentRoot` and must contain an `index.md`. Its first line contains the article title. Both the original plain-title form (`Your Title`) and the explicit `title: Your Title` form are supported, so existing posts do not need migration. An empty title stops generation with the offending path. The remainder is parsed with JetBrains Markdown and rendered into HTML. The generator maintains a `meta.toml` alongside each entry with publication/update dates, summaries, TOC data, source/configuration fingerprints, and generated-image fingerprints. The legacy `bodyMd5` key is retained for compatibility but contains a SHA-256 body digest. `updateDate` changes only when article source content or referenced image content changes; refreshing derived summaries, TOC data, templates, or cache metadata preserves it. An unreadable `meta.toml` is reported and never overwritten automatically.

When tags are used, put a comma-separated declaration directly on the second line. Duplicate names within an entry are removed while display spelling is preserved:

```markdown
title: Tagged article
tags: Kotlin, Static Site, 日本語

Article body starts here.
```

In the editor, the **タグ** field below the title reads and updates this line. Separate names with commas. The field appears when tags are enabled or the article already has a tag declaration. With tags enabled, the preview shows the tag links below the author.

### Markdown heading rules
- The top-of-page title is rendered as an `<h1>` from the first line, so keep in-body headings at `##` (h2) or deeper. In-body `#` headings are intentionally excluded from TOC generation.
- TOC entries are derived from rendered h2/h3 elements, ignore headings inside code fences, and receive unique anchors when headings repeat. On larger screens the TOC remains visible while the article scrolls.

## Generated Output
- A fully rendered `index.html` is emitted per entry directory, including metadata, author links, and embedded Markdown content.
- `paths.indexHtml` receives a landing page that lists up to 30 most recent entries (ordered lexicographically by directory), showing publication time in JST and a 140-character summary derived from the plain-text body.
- `paths.feedXml` is populated with an RSS 2.0 feed whose items link to `site.documentBaseUrl + entry.urlPath` and reuse the same summaries (properly HTML-escaped).
- When enabled, `[archive]` writes every entry to a month-grouped archive page and adds an Archive link to entry and index headers.
- When enabled, `[tags]` writes `tags/index.html` plus URL-encoded per-tag directories, displays tag links on entries, and recommends other entries by shared-tag count.

## Development & Testing
- `./gradlew build` compiles the Kotlin sources and run checks.
- `./gradlew test` executes the Kotest suites covering configuration parsing, Markdown ingestion, HTML generation, RSS output, and date handling.
- `./gradlew clean` removes build artefacts before regenerating outputs.
- `npm ci && npm run build:css` regenerates the committed production stylesheet after template or style changes.
- `npm run test:e2e` builds the shaded jar and verifies mobile overflow and desktop sticky TOC behavior in Chromium.
- When iterating locally, re-run `shadowJar` and invoke the jar with your config to update HTML and XML artifacts in place.
