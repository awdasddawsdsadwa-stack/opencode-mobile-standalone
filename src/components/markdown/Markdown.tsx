import { useMemo, type ReactNode } from "react"
import { View, Text, useColorScheme, Platform, type ImageStyle, type StyleProp, type ViewStyle, type TextStyle } from "react-native"
import { useMarkdown, Renderer } from "react-native-marked"
import { CodeBlock } from "./CodeBlock"
import { MarkdownImage } from "./MarkdownImage"
import { splitBold } from "../../lib/bold"
import { extractSingleUrl, openLink, splitTextWithUrls } from "./links"
import { getTheme, type Theme } from "../../lib/theme"
import { useTheme } from "../../stores/theme"

// Text of a paragraph, list item or heading is one selectable <Text>: hold a
// word to select it, then drag. Only that outer node is selectable; the spans
// inside it (bold, code, links) belong to its selection.
// Exported so the key generation can be driven directly (repro/verification
// harness, issue #255) without rendering the component.
export class CustomRenderer extends Renderer {
  // The theme's link style, for nodes the library's Parser never styles as
  // links: a URL inside backticks (codespan) and a bare URL GFM autolink
  // missed (text). The Parser passes the link style to link() itself.
  private linkStyle?: TextStyle
  // The outer node needs the text style too, not just the spans inside it:
  // Android measured it with its own default line height and cut off the last
  // line of any paragraph that mixed text and code.
  private baseStyle?: TextStyle

  constructor(linkStyle?: TextStyle, baseStyle?: TextStyle) {
    super()
    this.linkStyle = linkStyle
    this.baseStyle = baseStyle
  }

  // Base Renderer generates every React key via github-slugger, slugging the
  // same constant string ("react-native-marked-ele") on every call — one new
  // property on the slugger's `occurrences` object per rendered node in a
  // single parse. Past 196,607 nodes Hermes throws RangeError "Property
  // storage exceeds 196607 properties" (issue #255, Sentry
  // OPENCODE-MOBILE-Q). Keys only need to be unique within a parse, so use
  // a cheap counter instead: no per-node storage, no limit to hit. Every
  // base method (list/link/image/table/code/paragraph/...) calls
  // `this.getKey()`, so this one override covers all of them. The renderer
  // is created fresh per `children` value (below), so the counter restarts
  // per parse and keys stay stable for a given value.
  private keyCounter = 0

  getKey(): string {
    return `markdown-key-${this.keyCounter++}`
  }

  private plainText(children: string | ReactNode[], styles?: StyleProp<TextStyle>, selectable = false): ReactNode {
    return (
      <Text key={this.getKey()} style={styles} selectable={selectable}>
        {children}
      </Text>
    )
  }

  // CodeBlock draws its own box, so the library's container style is left out.
  code(text: string, language?: string, _containerStyle?: ViewStyle, _textStyle?: TextStyle) {
    return (
      <View key={this.getKey()}>
        <CodeBlock code={text} language={language} />
      </View>
    )
  }

  text(text: string | ReactNode[], styles?: TextStyle): ReactNode {
    // A bare URL GFM autolink missed (trailing punctuation, www. without
    // scheme — issue #284) arrives here as a raw string: split it out as a
    // link node instead of leaving it inert. The Parser also calls text()
    // with an already-rendered array (paragraph wrapper) — pass that through
    // untouched, its link tokens are already link nodes.
    if (typeof text !== "string") return this.plainText(text, [this.baseStyle, styles], true)
    // Bold the parser left as raw asterisks, usually a stray space the model put inside them.
    const spans = splitBold(text)
    if (spans.some((span) => span.bold)) {
      return spans.map((span) => (span.bold ? this.strong(span.text, { ...styles, fontWeight: "700" }) : this.text(span.text, styles)))
    }
    const segments = splitTextWithUrls(text)
    if (!segments.some((segment) => segment.url)) return this.plainText(text, styles)
    return segments.map((segment) =>
      segment.url ? this.link(segment.text, segment.url, this.linkStyle) : this.plainText(segment.text, styles),
    )
  }

  // Own link handling instead of inheriting the library default (issue
  // #284): same purple link style and accessibilityRole, but the press goes
  // through openLink — canOpenURL guard with an open/copy fallback — and the
  // node is NOT selectable. Selectable <Text> nested in a FlatList row is
  // unreliable on Android (RN#46999, see the header comment), and a link
  // that only selects is a link that never opens.
  link(children: string | ReactNode[], href: string, styles?: TextStyle, _title?: string): ReactNode {
    return (
      <Text key={this.getKey()} style={styles} accessibilityRole="link" accessibilityHint="Opens in a new window" onPress={() => openLink(href)}>
        {children}
      </Text>
    )
  }

  strong(children: string | ReactNode[], styles?: TextStyle): ReactNode {
    return this.plainText(children, styles)
  }

  em(children: string | ReactNode[], styles?: TextStyle): ReactNode {
    return this.plainText(children, styles)
  }

  del(children: string | ReactNode[], styles?: TextStyle): ReactNode {
    return this.plainText(children, styles)
  }

  heading(text: string | ReactNode[], styles?: TextStyle): ReactNode {
    return this.plainText(text, styles, true)
  }

  // The library puts no space after a list, or between its items.
  list(ordered: boolean, li: ReactNode[], listStyle?: ViewStyle, textStyle?: TextStyle, startIndex?: number): ReactNode {
    const items = li.map((item, i) => (
      <View key={i} style={{ marginBottom: i < li.length - 1 ? 6 : 0 }}>
        {item}
      </View>
    ))
    return (
      <View key={this.getKey()} style={{ marginBottom: 12 }}>
        {super.list(ordered, items, listStyle, textStyle, startIndex)}
      </View>
    )
  }

  codespan(text: string, styles?: TextStyle): ReactNode {
    // A URL in backticks lexes as a codespan, not a link — the screenshot
    // case in #284. A span that IS a single URL renders as a link (link
    // style + the link() press path), not an inert code box. Anything else
    // keeps the code styling and stays inert; fenced code blocks (code(),
    // above) are untouched.
    const url = extractSingleUrl(text)
    if (url) return this.link(text, url, this.linkStyle)
    return this.plainText(text, [styles, { fontStyle: "normal", fontWeight: "normal" }])
  }

  image(uri: string, alt?: string, style?: ImageStyle, title?: string): ReactNode {
    // .svg keeps the library's MDSvg — its fetch effect is already scoped
    // to [uri], so it does not loop.
    if (uri.endsWith(".svg")) return super.image(uri, alt, style, title)
    // Non-SVG images must NOT use the library's MDImage: its size-fetch
    // effect has no dependency array, so it refetches and setStates after
    // every render — an unbounded re-render loop that trips React's
    // "Maximum update depth exceeded" guard (issue #262, Sentry S/T).
    // MarkdownImage is the same rendering with the fetch scoped to [uri].
    return <MarkdownImage key={this.getKey()} uri={uri} alt={alt || title} style={style} />
  }
}

const mono = Platform.OS === "ios" ? "Menlo" : "monospace"

const LINE_HEIGHT = 25

// Marked styles built from the active theme preset (issue #292: exported
// so regression tests assert the real shipped styles). Inline code fill is
// the preset's translucent markdownCodeBg overlay, which reads correctly
// on any bubble color; the explicit borderWidth 0 pins the no-outline
// requirement from #292.
export function createMarkedTheme(t: Theme) {
  return {
    text: { color: t.textStrong, fontSize: 16, lineHeight: LINE_HEIGHT },
    paragraph: { marginTop: 0, marginBottom: 12, paddingVertical: 0 },
    h1: { fontSize: 22, fontWeight: "700" as const, color: t.textStrong, marginBottom: 8, marginTop: 12 },
    h2: { fontSize: 19, fontWeight: "600" as const, color: t.markdownH2, marginBottom: 6, marginTop: 10 },
    h3: { fontSize: 16, fontWeight: "600" as const, color: t.textStrong, marginBottom: 4, marginTop: 8 },
    link: { color: t.interactive },
    blockquote: {
      backgroundColor: "transparent",
      borderLeftWidth: 3,
      borderLeftColor: t.borderWeak,
      paddingLeft: 12,
      paddingVertical: 2,
      marginVertical: 4,
    },
    code: {
      backgroundColor: t.markdownCodeBg,
      color: t.interactive,
      fontFamily: mono,
      fontSize: 13,
      paddingHorizontal: 5,
      paddingVertical: 2,
      borderRadius: 4,
    },
    codespan: {
      backgroundColor: t.markdownCodeBg,
      color: t.interactive,
      fontFamily: mono,
      fontSize: 14,
      // Same as the text around it, or lines with code come out taller than
      // Android measured. Padding does nothing on a span inside text.
      lineHeight: LINE_HEIGHT,
      borderWidth: 0,
    },
    list: { marginBottom: 0 },
    li: { color: t.textStrong, fontSize: 16, lineHeight: LINE_HEIGHT },
    hr: { backgroundColor: t.borderWeak, height: 1, marginVertical: 12 },
    strong: { fontWeight: "700" as const },
    em: { fontStyle: "italic" as const },
    strikethrough: { textDecorationLine: "line-through" as const },
    image: { borderRadius: 8 },
  }
}

// Porcelain instances, kept for regression tests that assert shipped styles.
export const lightTheme = createMarkedTheme(getTheme(false))
export const darkTheme = createMarkedTheme(getTheme(true))

interface Props {
  children: string
}

export function Markdown({ children }: Props) {
  const isDark = useColorScheme() === "dark"
  const themeTokens = useTheme()
  const theme = useMemo(() => createMarkedTheme(themeTokens), [themeTokens])

  // A module-scope singleton renderer would share one CustomRenderer across
  // every Markdown instance and every streamed token forever, so the emitted
  // React keys would change on every token and remount the whole subtree
  // (resetting code-block scroll position, flashing content). Scoping the
  // renderer to `children` restarts the key counter per parse, so keys are
  // deterministic (and stable) for a given value, while re-renders with an
  // unchanged value stay memoized instead of creating a new renderer.
  const renderer = useMemo(() => new CustomRenderer(theme.link, theme.text), [children, theme.link, theme.text])

  // react-native-marked's default <RNMarkdown> export renders blocks inside a
  // FlatList. Chat messages are rendered inside app/session/[id].tsx's own
  // *inverted* FlatList (each row a MessageBubble) — nesting one
  // VirtualizedList inside another, especially an inverted one, is a known
  // React Native footgun where the inner list's content can fail to lay out
  // (renders zero height) instead of just warning. We already force
  // scrollEnabled: false and a large initialNumToRender here, which defeats
  // virtualization anyway, so there's nothing to lose by rendering the parsed
  // blocks directly with the useMarkdown hook instead (issue #104).
  const elements = useMarkdown(children ?? "", {
    renderer,
    styles: theme,
    colorScheme: isDark ? "dark" : "light",
  })

  if (!children?.trim()) return null

  return <View style={{ backgroundColor: "transparent" }}>{elements}</View>
}
