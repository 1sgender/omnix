//! Проверка живых серверов с компьютера: ссылки vless:// приходят строками на стандартный ввод.
//! Печатает только номер, время и причину отказа. Сами ссылки не показывает.
//! С ключом `open` открывает путь через самый быстрый сервер и держит его, пока не закроют ввод.

use jarvis_vpn::road;
use std::io::{BufRead, Write};

fn main() {
    let keep = std::env::args().nth(1).as_deref() == Some("open");
    let mut input = std::io::stdin().lock().lines().map_while(Result::ok);
    let links: Vec<String> = input.by_ref().take_while(|line| !line.trim().is_empty()).collect();
    let checks: Vec<_> = links
        .iter()
        .cloned()
        .map(|link| std::thread::spawn(move || road::probe(link, 12_000)))
        .collect();
    let mut best: Option<(u64, usize)> = None;
    for (index, check) in checks.into_iter().enumerate() {
        let answer = check.join().unwrap();
        let ms = answer["ms"].as_u64().unwrap_or(0);
        if answer["ok"] == true {
            println!("{} ok {ms}", index + 1);
            if best.is_none_or(|(fastest, _)| ms < fastest) {
                best = Some((ms, index));
            }
        } else {
            println!("{} no {ms} {}", index + 1, answer["error"].as_str().unwrap_or(""));
        }
    }
    let Some((_, index)) = best.filter(|_| keep) else { return };
    let road = road::open(links[index].clone());
    println!("open {} {} {} {}", index + 1, road["socks"].as_str().unwrap_or(""), road["user"].as_str().unwrap_or(""), road["pass"].as_str().unwrap_or(""));
    let _ = std::io::stdout().flush();
    let _ = input.next();
}
