//! Дополнение OMNIX внутри настоящего ядра YaJarvis. Сервер подменён: проверяем, что колонка
//! отправляет и что скажет вслух. Файл кладёт в `jarvis/core/src` проверка `station.yml`.
use super::*;
use crate::settings::Store;
use std::sync::Arc;

const SERVER: &str = r#"
    jarvis.settings = { code = 'TEST-CODE' }
    local BASE = 'https://omnix.144.31.14.236.sslip.io'
    local connected = 0
    local function reply(status, value)
        return { ok = status < 300, status = status, body = jarvis.json.encode(value) }
    end
    jarvis.fetch = function(url, opts)
        local body, device = jarvis.json.decode(opts.body), opts.headers['X-Omnix-Device']
        assert(#device == 40 and device:match('^station%-%x+$'), device)
        if url == BASE .. '/v1/station/connect' then
            assert(body.code == 'TEST-CODE' and body.device_id == device)
            connected = connected + 1
            return reply(200, { access_token = 'key-' .. connected })
        end
        assert(opts.headers.Authorization == 'Bearer key-' .. connected, 'не тот ключ')
        if url == BASE .. '/v1/station/speak' then
            assert(opts.response_encoding == 'base64' and utf8.len(body.text) <= 700)
            return { ok = true, status = 200, body_base64 = 'AAABAAIAAwA=' }
        end
        if url == BASE .. '/v1/stt/transcribe' then
            assert(body.audio == 'UklGRg==' and body.prompt == 'Омни' and body.languageHint == 'ru')
            return reply(200, { text = ' который час ' })
        end
        assert(url == BASE .. '/v1/ai/execute', url)
        assert(body.source == 'VOICE' and body.privacyLevel == 'NORMAL')
        assert(body.systemContext:find('Ты Омни.', 1, true) and not body.systemContext:find('Джарвис', 1, true))
        assert(body.systemContext:find('- probe: Лампа', 1, true), body.systemContext)
        if body.text == 'который час' then
            local h = body.history
            assert(#h == 2 and h[1].role == 'user' and h[1].content == 'привет' and h[2].role == 'assistant')
            return reply(200, { text = 'Полдень.' })
        elseif body.text == 'включи свет' then
            return reply(200, { text = '{"tool":"probe","arguments":{"x":"свет включён"}}' })
        elseif body.text:find('^Результат действия: свет включён') then
            return reply(200, { text = 'Готово, свет горит.' })
        elseif body.text == 'позвони маме' then
            return reply(200, { text = '{"tool":"call","arguments":{}}' })
        elseif body.text == 'ключ устарел' then
            if connected == 1 then return reply(401, { error = { code = 'UNAUTHORIZED' } }) end
            return reply(200, { text = 'Снова на связи.' })
        end
        return reply(429, { error = { code = 'QUOTA_EXCEEDED', retry_after = tonumber(body.text) } })
    end
"#;

fn station(file: &str) -> String {
    let dir = std::env::var("OMNIX_STATION").expect("OMNIX_STATION: корень OMNIX");
    std::fs::read_to_string(std::path::Path::new(&dir).join("app/src/main/assets/station").join(file)).unwrap()
}

async fn host(manifest: &str, script: &str) -> (std::path::PathBuf, Arc<Host>) {
    let dir = std::env::temp_dir().join(format!("omnix-station-{}", crate::settings::rand_hex(6)));
    let plugin = dir.join("plugins/omnix");
    std::fs::create_dir_all(&plugin).unwrap();
    std::fs::write(plugin.join("plugin.json"), manifest).unwrap();
    std::fs::write(plugin.join("main.lua"), script).unwrap();
    std::fs::write(plugin.join("icon.svg"), station("icon.svg")).unwrap();
    let host = Host::new(dir.clone(), crate::plugins::Hooks::default());
    host.load().await;
    (dir, host)
}

#[tokio::test]
async fn station_talks_to_omnix() {
    let mut manifest: Value = serde_json::from_str(&station("plugin.json")).unwrap();
    manifest["permissions"] = json!(["network", "storage", "timers", "tools"]);
    let script = format!(
        "{SERVER}\nlocal mod = (function()\n{}\nend)()\n{}\nreturn mod",
        station("main.lua"),
        "mod.tools = { { name = 'probe', description = 'Лампа', parameters = { type = 'object' }, handler = function(a) return a.x end } }"
    );
    let (dir, host) = host(&manifest.to_string(), &script).await;
    let tools = Tools::new(host.clone(), Store::open(dir.join("settings.json")).unwrap());
    let profile = Profile { llm_engine: "omnix".into(), ..Default::default() };
    let history = [
        Turn { role: "user", content: "привет".into() },
        Turn { role: "assistant", content: "Слушаю.".into() },
    ];
    for (question, answer) in [
        ("который час", "Полдень."),
        ("включи свет", "Готово, свет горит."),
        ("позвони маме", "Этого я на колонке не умею."),
        ("ключ устарел", "Снова на связи."),
        ("30", "Запас ответов кончился. Он пополнится примерно через 1 минуту."),
        ("660", "Запас ответов кончился. Он пополнится примерно через 11 минут."),
        ("9000", "Запас ответов кончился. Он пополнится примерно через 3 часа."),
        ("нет времени", "Запас ответов кончился. Он пополнится сам."),
    ] {
        let reply = ask_with_history(
            &host, &Settings::default(), &profile, "Ты Джарвис.", &history, question, &tools, host.tools(),
        ).await;
        assert_eq!(reply.as_deref(), Ok(answer), "{question}");
    }
    let heard = host.plugin_stt("omnix", json!({"audio_b64": "UklGRg==", "format": "wav", "language": "ru"})).await.unwrap();
    assert_eq!(heard["text"], "который час");
    let long = "Это длинный ответ. ".repeat(80);
    for text in ["Готово, свет горит.", long.as_str()] {
        let said = host.plugin_tts("omnix", json!({"text": text, "voice": "omnix"})).await.unwrap();
        assert_eq!((&said["audio"], &said["rate"]), (&json!("AAABAAIAAwA="), &json!(16000)));
    }
    host.stop_all().await;
    std::fs::remove_dir_all(dir).unwrap();
}

/// Пакет как есть: ядро его принимает, а без кода колонка говорит, что сделать.
#[tokio::test]
async fn station_package_asks_for_the_code() {
    let (dir, host) = host(&station("plugin.json"), &station("main.lua")).await;
    assert_eq!(host.stt_plugins(), vec![json!({"id": "omnix", "name": "OMNIX"})]);
    assert_eq!(host.text_plugins()[0]["id"], "omnix");
    assert_eq!(host.tts_plugins()[0]["id"], "omnix");
    let tools = Tools::new(host.clone(), Store::open(dir.join("settings.json")).unwrap());
    let profile = Profile { llm_engine: "omnix".into(), ..Default::default() };
    let reply = ask(&host, &Settings::default(), &profile, "Ты Джарвис.", "привет", &tools, vec![]).await;
    assert!(reply.as_ref().is_err_and(|e| e.contains("Я → Колонка")), "{reply:?}");
    host.stop_all().await;
    std::fs::remove_dir_all(dir).unwrap();
}

/// Готовый архив ставится так же, как из панели колонки.
#[tokio::test]
async fn station_zip_installs() {
    let Ok(zip) = std::env::var("OMNIX_ZIP") else { return };
    let dir = std::env::temp_dir().join(format!("omnix-zip-{}", crate::settings::rand_hex(6)));
    let host = Host::new(dir.clone(), crate::plugins::Hooks::default());
    let done = host.install(&std::fs::read(zip).unwrap(), "file", false).await;
    assert_eq!(done.map(|d| d.manifest.id), Ok("omnix".into()));
    host.stop_all().await;
    std::fs::remove_dir_all(dir).unwrap();
}
