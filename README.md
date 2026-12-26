# Claude Code (Android)

Apni khud ki Claude Code jaisi Android app. Kotlin + Jetpack Compose mein bani hai.
Ye ek personal project hai, Anthropic ka official app nahi.

## Kya kar sakti hai

- **Chat:** Claude se coding sawal poochho, jawab streaming mein aata hai.
- **File agent:** Claude aapke workspace folder mein files list, read, write, edit aur delete kar sakta hai, aur `run_command` se chhoti shell commands chala sakta hai.
- **Files tab:** Workspace ki files dekh sakte ho, text file ko edit aur save kar sakte ho.
- **Settings tab:** do sections hain:
  1. **Provider API key:** provider select karo (Anthropic, Google Gemini, xAI Grok, OpenRouter, DeepSeek, Groq, Mistral, OpenAI), uski API key daalo, "Models fetch karo" dabao aur list se model select karo. Fetch hue saare models save ho jaate hain.
  2. **Custom endpoint:** naam, URL, API type (OpenAI-compatible / Anthropic / Gemini) aur key daalo, phir models fetch karke model select karo.

Workspace folder: `Android/data/com.claudecode.mobile/files/workspace`

## API key

1. Apne provider (jaise Google AI Studio se Gemini key, console.anthropic.com se Claude key, openrouter.ai se OpenRouter key) par account banao aur API key lo.
2. App kholo -> Settings -> Section 1 mein provider select karo -> key paste karo -> "Models fetch karo" -> model select karo -> Save karo.
   Chat screen mein title ke neeche model name par tap karo -> model switch kar sakte ho (saved models ki list se, search ke saath).
3. Custom endpoint ke liye Section 2 bharo: name, URL, API type, key -> models fetch karo -> Save karo.
4. Key phone par app ke private storage mein rehti hai. Chat mein ya kisi file mein key na daalo.

## Build kaise kare

**Android Studio se (aasan tarika):**
1. Android Studio (latest) kholo -> Open -> is folder ko select karo.
2. Gradle sync hone do.
3. Phone USB se jodo (USB debugging on) ya emulator chalao -> Run.
4. APK: Build -> Build Bundle(s) / APK(s) -> Build APK(s).

**Command line se:**
```bash
# JDK 17+ aur Android SDK (platform 36, build-tools 36.0.0) chahiye
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
adb install app/build/outputs/apk/debug/app-debug.apk
```

## Limits

- `run_command` Android ke chhote `sh` shell mein chalta hai (20 second timeout). Har command available nahi hoti. Python/Node/git shayad phone par na ho.
- App sirf apne workspace folder mein kaam karta hai, phone ki baaki files nahi chhuti.
- Chat history sirf app khuli rehne tak rehti hai. New chat (+) se saaf hoti hai.
- API calls ka kharcha aapke chosen provider ke account se hota hai.
- Anthropic par thinking blocks aur prompt caching jaisi Claude-specific cheezein hain; baaki providers normal chat + tools use karte hain.
