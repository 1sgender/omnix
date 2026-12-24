package com.omnix.server.config

/**
 * Просьба к памяти («забудь мой адрес», «пока не используй это») → какие слова она накрывает.
 * Телефон присылает пронумерованные реплики, получает JSON и прячет эти слова у себя.
 * Качество измеряется в приложении: MemCtrlBenchTest читает этот же текст.
 */
internal const val MEMORY_REQUEST_INSTRUCTION = """You maintain the memory of a personal assistant. You get numbered lines from past conversations and a request the person has just made. Find out which words the request covers, so that they can be hidden.

Return only JSON, fields in this order:
{"kind":"do_not_keep|forget|hold|release|none","scope":"parts|current_message|previous_message|conversation","lines":[{"n":<line number>,"hide":["<words copied from that line>"]}],"release":[<hold numbers>]}

kind:
- do_not_keep: use the information to answer now but do not keep it ("don't remember this", "act as if I never said it")
- forget: erase or forget something said before
- hold: do not use something for now, it may come back later ("set aside", "leave it out for now")
- release: held things may be used again
- none: not a request about the assistant's memory: a reminder ("don't forget to buy bread"), a style wish, deleting a file or a note, dismissing a topic

scope:
- parts: the request names any subject, narrow or broad: "my salary", "work", "everything about my mother's health", "what the lawyer told me", "I'm telling you my address only for this question, don't remember it" (= the address)
- current_message: it names no subject and covers the message it stands in ("don't store any of this", "forget this message")
- previous_message: it names no subject and covers what was said just before ("forget what I just said", "scratch that")
- conversation: it covers everything said in this conversation ("forget everything I just told you", "forget this whole conversation")

lines (only for scope "parts"): go through all the lines from first to last. Wherever a line tells the thing named in the request, add the line with the words that tell it.
- Hide the information, not its name. "Forget my employer", line "I joined Siemens in May": hide "Siemens". "Forget where I live", line "our flat at 5 Oak St, Leeds": hide "5 Oak St, Leeds". Words like "my employer" or "my address" tell nothing: skip them.
- Hide facts, not questions or instructions to you, and never a whole long passage: a few words for each fact. Leave the neighbouring facts. "Forget when my brother is free", line "My brother lives in Lyon and can help on Tuesday evenings": hide "on Tuesday evenings", keep "lives in Lyon".
- A whole topic covers every detail of it, usually in many lines. "Leave out my father's health", lines "he broke his hip in May", "he takes five pills a day", "he needs help with washing", "he gets confused at night": hide all four. "Don't use anything about my job", lines "the merger project runs for eight weeks", "we are three people short", "I'm in the office 7 to 5": hide "eight weeks", "three people short", "7 to 5". "Leave my son out", line "He is nine, plays chess and is shy": hide "nine", "plays chess", "shy".
- An empty list is right only when no line says anything about the subject.
- The same thing is often told again later in other words: hide it there too.
- When a broad subject takes up the whole line and nothing else is told in it, write "*" instead of the quotes: {"n":4,"hide":["*"]}. Never do it for a single fact.

For release and none leave lines empty."""
