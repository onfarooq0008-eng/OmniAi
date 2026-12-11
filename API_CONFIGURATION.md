# Provider configuration

Keys are entered in the app (Settings > Providers), encrypted with the Android Keystore, and sent only to the provider.
Never put keys in the repository.

## NVIDIA NIM
1. Get a key at <https://build.nvidia.com> (keys start with `nvapi-`).
2. Add provider > preset **NVIDIA NIM**. Base URL `https://integrate.api.nvidia.com/v1`, protocol OpenAI-compatible, Bearer auth.
3. Paste the key, **Test connection**, refresh models, pick one. Models are listed from the provider; tool and vision
   support are shown as *unknown* unless the API says so. Not every catalog model supports tool calling: in Agent mode
   the app falls back to strict JSON if a model rejects tools (Settings > Agent > Tool calling).

## OpenRouter
1. Key at <https://openrouter.ai/settings/keys>.
2. Preset **OpenRouter**, base URL `https://openrouter.ai/api/v1`. Test Connection calls `/key`, which does verify the key.
3. OpenRouter reports cost per request; the Usage screen shows it only when the response includes it.

## OpenAI, Gemini, Anthropic
Use the presets. Gemini uses the `generativelanguage.googleapis.com` API with `x-goog-api-key`; Anthropic uses
`x-api-key` with `anthropic-version`. Other presets (Groq, Mistral, DeepSeek, xAI, Together) are OpenAI-compatible.

## Custom endpoint
Name, base URL (https only; the app blocks plain http, so a local http server needs an https tunnel or reverse proxy), protocol (OpenAI / Anthropic / Gemini
style), model id, auth header and scheme (for example `Authorization: Bearer`, or `api-key` with no scheme), extra
headers, and JSON body overrides merged into each request. Extra headers are stored unencrypted in the app database: put the API key in the key field (with the auth header name and scheme), never in extra headers.

## What "Test connection" means
It reports exactly what was checked. A public model list answering does **not** prove your key works, and the app says so;
a successful minimal completion or a key-check endpoint (OpenRouter `/key`) does. Errors are classified: bad key, no
access to the model, rate limit, quota, timeout, offline, server error, model not found, tools unsupported, and so on.

## Multiple accounts
Add the same provider several times with different keys; each is its own account and can be disabled. Council members pick an account + model; keys are never shared between members.
