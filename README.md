# Gradient Chat SDK (Android)

Embed Gradient Labs' AI chat in your Android app. A thin wrapper that hosts the
chat in a WebView you place in your own screen, plus a small native API
(`boot`, the chat view, listeners). Min SDK 24.

## See it working

Install the sample app from [Firebase App Distribution](https://appdistribution.firebase.dev/i/06143a9e7fa88dd3),
no build needed.

## Add it to your app

The SDK is served by [JitPack](https://jitpack.io/#gradientlabs-ai-external/gradient-labs-android-sdk),
straight from this repo's release tags. No token is needed.

Add the repository to `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io") {
            content { includeGroup("com.github.gradientlabs-ai-external") }
        }
    }
}
```

Then add the dependency, using a tag from
[Releases](https://github.com/gradientlabs-ai-external/gradient-labs-android-sdk/releases):

```kotlin
implementation("com.github.gradientlabs-ai-external:gradient-labs-android-sdk:v0.8.1")
```

## Quick start

Your backend mints a short-lived HS256 JWT (5 minutes recommended), signed with
your widget secret. Its protected header contains `alg: HS256` and the widget
key as `kid`. Its claims contain the user's ID as `sub` plus `iat` and `exp`.
The lifetime (`exp - iat`) must not exceed 1 hour. Find the widget key and
secret in `app.gradient-labs.ai/<company>/<branch>/workspace-settings/chat-sdk`.

Boot the SDK once you have the JWT:

```kotlin
GradientChat.boot(context, GradientChatConfig(widgetKey = "wpk_…", userJwt = backend.fetchJwt()))
```

Then place `GradientChatView` in your own screen and navigate to that screen
like any other:

```kotlin
@Composable
fun SupportScreen() {
    Scaffold { innerPadding ->
        GradientChatView(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding(),
        )
    }
}
```

The chat doesn't pad itself for the system bars or the keyboard. Your screen
does, as `padding(innerPadding)` and `imePadding()` do above.

Call `GradientChat.logout()` on sign-out. It clears the JWT, the conversation
token and the tags, and signs a chat on screen out in place. A fresh JWT from
`GradientChat.setUserJwt(...)` signs it back in.

### Without Compose

Apps that don't use Compose add `GradientChatAndroidView`, a `FrameLayout`, to
their layout. Set `showNavigationBar` before adding it, and call `destroy()`
when the screen that owns it is destroyed:

```kotlin
class SupportActivity : AppCompatActivity() {
    private lateinit var chat: GradientChatAndroidView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        chat = GradientChatAndroidView(this)
        setContentView(chat)
    }

    override fun onDestroy() {
        chat.destroy()
        super.onDestroy()
    }
}
```

Size the view clear of the system bars and the keyboard, for example by padding
its parent with the `systemBars()` and `ime()` window insets.

### Your activity

- **Rotation.** Declare `android:configChanges` on the activity that shows the
  chat, so rotating the device doesn't recreate the activity and reload the
  chat:

  ```xml
  <activity
      android:name=".MainActivity"
      android:configChanges="orientation|screenSize|smallestScreenSize|screenLayout|uiMode|keyboard|keyboardHidden|navigation" />
  ```

- **Attachments.** The activity must be a `ComponentActivity` (an
  `AppCompatActivity` is one). Otherwise the file picker doesn't open.
- **Back.** The system Back button first closes anything the chat has open on
  top, such as a full-screen image. Otherwise it goes to your app's own back
  handling, as on any other screen. The Back button in the chat's own bar calls
  `onChatCloseRequested()` instead (see below).
- **One chat at a time.** Show a single chat view. Only the most recently
  shown one is live. Another one stops sending callbacks and ignores
  `GradientChat` calls until it is shown again.

## Your own navigation bar

By default the chat draws its own bar with Back, End chat and Start new chat.
Pass `showNavigationBar = false` to hide it when your screen draws its own,
then offer the same actions with two methods. Show only one bar, the chat's or
yours.

```kotlin
@Composable
fun SupportScreen(conversationInProgress: Boolean, onBack: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Support") },
                navigationIcon = { TextButton(onClick = onBack) { Text("Back") } },
                actions = {
                    if (conversationInProgress) {
                        TextButton(onClick = { GradientChat.endConversation() }) { Text("End chat") }
                    } else {
                        TextButton(onClick = { GradientChat.startNewConversation() }) { Text("New chat") }
                    }
                },
            )
        },
    ) { innerPadding ->
        GradientChatView(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding(),
            showNavigationBar = false,
        )
    }
}
```

- `endConversation` works only while a conversation is in progress.
  `startNewConversation` works only once the conversation has ended. Called at
  the wrong time, nothing happens and `onResult` receives `false`.
- Track which one applies from the `Started` and `Ended` events (see below).
- `endConversation` shows no confirmation prompt, unlike the chat's own End
  chat button. Show your own first if you want one.

## Checking WebView support

The chat needs an Android System WebView that supports `WEB_MESSAGE_LISTENER`.
On an older WebView the chat still loads, but no callbacks, JWT refreshes, deep
links or close requests reach your app. Check before showing the chat and send
those users to another support channel:

```kotlin
if (GradientChat.isSupported(context)) {
    openSupportScreen()
} else {
    openSupportFallback()
}
```

## Listening for callbacks

Register a `GradientChatListener`. All four callbacks are optional:

```kotlin
GradientChat.addListener(object : GradientChatListener {
    // The session couldn't be established or expired. Mint a fresh JWT.
    // Respect backoff for GradientChatAuthError.RateLimited.
    override fun onAuthError(error: GradientChatAuthError) {
        GradientChat.setUserJwt(backend.fetchJwt())
    }

    // Chat lifecycle events: Started, HandedOff, MessageReceived, Ended, SurveySubmitted.
    override fun onChatEvent(event: GradientChatEvent) {
        when (event) {
            is GradientChatEvent.Started -> { /* event.conversationId, event.internalId */ }
            GradientChatEvent.HandedOff -> { /* a human agent took over */ }
            is GradientChatEvent.MessageReceived -> { /* event.messageId, event.sender */ }
            GradientChatEvent.Ended -> { /* the conversation ended */ }
            is GradientChatEvent.SurveySubmitted -> { /* event.resolved */ }
            is GradientChatEvent.DeeplinkRequested -> {
                // Open the screen event.url points to. When event.requestId is
                // set, report the flow's result using
                // GradientChat.completeInteractiveTool(event.requestId, result).
            }
        }
    }

    // The chat can't be shown. Hide the entry point or show a fallback.
    // reason is NOT_AVAILABLE (a problem on our side) or FAILED_TO_LOAD (the
    // widget failed to load, e.g. no network). After FAILED_TO_LOAD the chat
    // tries again the next time its view is shown.
    override fun onChatUnavailable(reason: GradientChatUnavailableReason) { /* … */ }

    // The user tapped Back in the chat's own bar. The chat can't close itself,
    // so navigate away from the screen that shows it. Never fires while the
    // bar is hidden.
    override fun onChatCloseRequested() { /* … */ }
})
```

Register once in `Application.onCreate` (lives for the process) or at Activity
scope with a paired `removeListener` in `onDestroy`. All callbacks fire on the
main thread.

## Migrating from present()

`present()` opens the chat as its own full-screen screen. It still works in
0.8.0 but is deprecated and will be removed in a later release. Replace each
call as follows:

| Deprecated | Replacement |
| --- | --- |
| `GradientChat.present(activity)` | Place `GradientChatView` or `GradientChatAndroidView` in your own screen and navigate to it. |
| `GradientChat.dismiss()` | Navigate away from your screen. The chat closes with it. |
| `GradientChatListener.onChatDismissed()` | `onChatCloseRequested()` for the Back button in the chat's own bar. Your own navigation tells you when your screen closes. |
