//! «Омни» в настоящем детекторе колонки: файл читается, слово слышно, обычная речь не будит.
//! Файл кладёт в `jarvis/dsp/tests` проверка `station.yml`. Голоса в записях синтетические (Piper).
use jarvis_dsp::{Wake, oww::Oww};

fn read(path: &str) -> Vec<u8> {
    let dir = std::env::var("OMNIX_STATION").expect("OMNIX_STATION: корень OMNIX");
    std::fs::read(std::path::Path::new(&dir).join(path)).unwrap()
}

/// Сколько раз колонка проснулась. Звук подаём так же, как микрофон: по 10 мс.
fn wakes(wav: &str, sensitivity: i64) -> usize {
    let features = std::fs::read(concat!(env!("CARGO_MANIFEST_DIR"), "/../../models/oww.bin")).unwrap();
    let mut wake = Oww::load(&features, &read("app/src/main/assets/station/omni.bin"), Box::new(move || sensitivity)).unwrap();
    let raw = read(wav);
    let pcm: Vec<i16> = raw[44..].chunks_exact(2).map(|b| i16::from_le_bytes([b[0], b[1]])).collect();
    pcm.chunks(160).filter(|chunk| wake.feed(chunk)).count()
}

#[test]
fn hears_omni() {
    assert_eq!(wakes("tools/station/check/omni.wav", 5), OMNI);
}

#[test]
fn ordinary_speech_does_not_wake() {
    assert_eq!(wakes("tools/station/check/speech.wav", 5), 0);
}

const OMNI: usize = 6;
