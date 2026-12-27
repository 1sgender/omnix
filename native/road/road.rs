//! Мост между приложением OMNIX и модулем VPN из YaJarvis (MIT).
//!
//! Приложение видит три действия: проверить сервер, открыть путь через него, закрыть путь. Открытый путь
//! это SOCKS5 на самом телефоне с одноразовым паролем: им пользуются только запросы OMNIX к своему
//! серверу, остальной интернет телефона не меняется.
//!
//! Отдельная библиотека JNI не подключается, чтобы список зависимостей YaJarvis остался закреплённым:
//! нужны всего три функции таблицы JNI, и их номера заданы спецификацией.

use crate::Vpn;
use serde_json::{Value, json};
use std::{
    ffi::{CStr, CString, c_char, c_void},
    future::Future,
    mem::transmute,
    ptr::null_mut,
    sync::{LazyLock, OnceLock, mpsc},
    time::Duration,
};
use tokio::runtime::{Builder, Handle};

type Env = *mut *const *const c_void;
type Object = *mut c_void;

const NEW_STRING_UTF: usize = 167;
const GET_STRING_UTF_CHARS: usize = 169;
const RELEASE_STRING_UTF_CHARS: usize = 170;

/// Дольше любой проверки: защита на случай, если рабочий поток не ответит вовсе.
const PATIENCE: Duration = Duration::from_secs(25);

static ROAD: LazyLock<Vpn> = LazyLock::new(Vpn::new);

fn worker() -> Option<&'static Handle> {
    static WORKER: OnceLock<Option<Handle>> = OnceLock::new();
    WORKER
        .get_or_init(|| {
            let runtime = Builder::new_current_thread().enable_all().build().ok()?;
            let handle = runtime.handle().clone();
            std::thread::Builder::new()
                .name("omnix-road".into())
                .spawn(move || runtime.block_on(std::future::pending::<()>()))
                .ok()?;
            Some(handle)
        })
        .as_ref()
}

/// Сбой внутри модуля это ответ с ошибкой, а не падение приложения.
fn run(work: impl Future<Output = Result<Value, String>> + Send + 'static) -> Value {
    let Some(worker) = worker() else {
        return json!({"error": "не запустился рабочий поток"});
    };
    let (send, receive) = mpsc::channel();
    worker.spawn(async move {
        let _ = send.send(work.await);
    });
    match receive.recv_timeout(PATIENCE) {
        Ok(Ok(value)) => value,
        Ok(Err(error)) => json!({"error": error}),
        Err(_) => json!({"error": "модуль не ответил"}),
    }
}

/// Проверяет сервер настоящим запросом через него. Открытый путь не трогает.
pub fn probe(link: String, timeout_ms: u64) -> Value {
    run(Vpn::probe(json!({"link": link, "timeout_ms": timeout_ms})))
}

/// Открывает путь через сервер вместо прежнего.
pub fn open(link: String) -> Value {
    run(async move { ROAD.request(json!({"link": link})).await })
}

pub fn close() -> Value {
    run(async { ROAD.request(json!({"link": ""})).await })
}

/// Только ASCII: таблица JNI ждёт изменённый UTF-8, и символ вне основной плоскости уронил бы приложение.
fn ascii(value: &Value) -> String {
    let mut out = String::new();
    for symbol in value.to_string().chars() {
        if symbol.is_ascii() {
            out.push(symbol);
        } else {
            for unit in symbol.encode_utf16(&mut [0; 2]) {
                out.push_str(&format!("\\u{unit:04x}"));
            }
        }
    }
    out
}

unsafe fn function(env: Env, index: usize) -> *const c_void {
    unsafe { *(*env).add(index) }
}

unsafe fn text(env: Env, value: Object) -> Option<String> {
    if value.is_null() {
        return None;
    }
    unsafe {
        let get: extern "system" fn(Env, Object, *mut u8) -> *const c_char = transmute(function(env, GET_STRING_UTF_CHARS));
        let release: extern "system" fn(Env, Object, *const c_char) = transmute(function(env, RELEASE_STRING_UTF_CHARS));
        let chars = get(env, value, null_mut());
        if chars.is_null() {
            return None;
        }
        let text = CStr::from_ptr(chars).to_str().ok().map(str::to_owned);
        release(env, value, chars);
        text
    }
}

unsafe fn answer(env: Env, value: &Value) -> Object {
    let Ok(text) = CString::new(ascii(value)) else {
        return null_mut();
    };
    unsafe {
        let new: extern "system" fn(Env, *const c_char) -> Object = transmute(function(env, NEW_STRING_UTF));
        new(env, text.as_ptr())
    }
}

fn unreadable() -> Value {
    json!({"error": "ссылка не читается"})
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_com_omnix_assistant_core_network_road_RoadNative_probe(env: Env, _: Object, link: Object, timeout_ms: i32) -> Object {
    unsafe {
        let value = text(env, link).map_or_else(unreadable, |link| probe(link, timeout_ms.max(0) as u64));
        answer(env, &value)
    }
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_com_omnix_assistant_core_network_road_RoadNative_open(env: Env, _: Object, link: Object) -> Object {
    unsafe {
        let value = text(env, link).map_or_else(unreadable, open);
        answer(env, &value)
    }
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_com_omnix_assistant_core_network_road_RoadNative_close(env: Env, _: Object) -> Object {
    unsafe { answer(env, &close()) }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn answers_are_ascii_and_still_the_same_json() {
        let value = json!({"error": "нет «связи» 🇫🇮"});
        let text = ascii(&value);
        assert!(text.is_ascii());
        assert_eq!(serde_json::from_str::<Value>(&text).unwrap(), value);
    }

    #[test]
    fn a_bad_link_is_an_answer_not_a_crash() {
        assert!(open("vless://".into())["error"].is_string());
        assert!(probe("ничего".into(), 1000)["error"].is_string());
        assert_eq!(close(), json!({}));
    }

    #[test]
    fn a_failure_inside_the_module_is_an_answer() {
        let broken = async {
            if ROAD.stopped.load(std::sync::atomic::Ordering::SeqCst) {
                return Ok(json!({}));
            }
            panic!("проверка")
        };
        assert_eq!(run(broken), json!({"error": "модуль не ответил"}));
        assert_eq!(close(), json!({}));
    }
}
