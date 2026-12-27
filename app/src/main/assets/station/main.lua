-- OMNIX на Яндекс Станции: дополнение для YaJarvis (github.com/newfpv/YaJarvis).
-- Колонка слышит «Омни», а понимает речь и отвечает сервер OMNIX.

local SERVER = "https://omnix.144.31.14.236.sslip.io"
local CONTEXT_MAX = 8000 -- сервер принимает 9000 символов подсказки
local HISTORY_MAX = 12
local MESSAGE_MAX = 1500
local AUDIO_MAX = 1000 * 1000 -- колонка отправляет не больше 1 МБ за раз
local SPEECH_MAX = 700 -- вслух: около 45 секунд, дольше слушать никто не станет
local CALL_RULE = "Чтобы выполнить действие на колонке, ответь ТОЛЬКО одной строкой JSON: "
  .. '{"tool":"имя","arguments":{}}. Имя бери из списка. Если действие не нужно, отвечай обычными словами.'

-- YaJarvis обрывает ответ через 20 секунд: на код (5 с) и на вопрос (14 с) вместе должно хватить.

local call_number = 0

local function cut(text, max)
  text = tostring(text or "")
  local ok, length = pcall(utf8.len, text)
  if not ok or not length then return text:sub(1, max) end
  if length <= max then return text end
  return text:sub(1, utf8.offset(text, max + 1) - 1)
end

local function trim(text)
  return (tostring(text or ""):gsub("^%s+", ""):gsub("%s+$", ""))
end

-- ---------------------------------------------------------------- связь с сервером

local function device()
  local id = jarvis.store.get("device")
  if type(id) ~= "string" or #id < 8 then
    local parts = {}
    for i = 1, 8 do parts[i] = string.format("%04x", jarvis.random(0, 65535)) end
    id = "station-" .. table.concat(parts)
    jarvis.store.set("device", id)
  end
  return id
end

--- Ответ сервера: код и разобранное тело. nil вместо кода — связи нет.
--- sound: ответ — звук, вместо тела возвращается base64.
local function post(path, body, timeout_ms, sound)
  local headers = { ["Content-Type"] = "application/json", ["X-Omnix-Device"] = device() }
  local token = jarvis.store.get("token")
  if token then headers["Authorization"] = "Bearer " .. token end
  local ok, response = pcall(jarvis.fetch, SERVER .. path, {
    method = "POST", headers = headers, body = jarvis.json.encode(body), timeout_ms = timeout_ms,
    response_encoding = sound and "base64" or nil,
  })
  if not ok then return nil, {} end
  if sound then return response.status, { audio = response.body_base64 } end
  local parsed, data = pcall(jarvis.json.decode, response.body or "")
  return response.status, (parsed and type(data) == "table") and data or {}
end

local CONNECT_ERRORS = {
  [400] = "Код OMNIX введён с ошибкой",
  [402] = "Подписка OMNIX закончилась",
  [403] = "Этот код уже занят другой колонкой",
  [404] = "Этот код больше не действует. Подключите колонку в приложении OMNIX ещё раз",
  [409] = "К OMNIX подключено слишком много колонок. Отключите лишнюю в приложении",
  [410] = "Код устарел. Подключите колонку в приложении OMNIX ещё раз",
  [429] = "Слишком много попыток, подождите минуту",
}

--- Меняет код из приложения на ключ колонки. Повтор с тем же кодом безопасен: сервер узнаёт колонку.
local function activate()
  local code = trim(jarvis.settings.code)
  if code == "" then return false, "Откройте приложение OMNIX: Я → Колонка" end
  local status, data = post("/v1/station/connect", { code = code, device_id = device() }, 5000)
  if not status then return false, "Нет связи с сервером OMNIX" end
  if status ~= 200 or type(data.access_token) ~= "string" then
    return false, CONNECT_ERRORS[status] or "Сервер OMNIX не принял код"
  end
  jarvis.store.set("token", data.access_token)
  jarvis.store.set("code_mark", jarvis.md5(code))
  return true
end

local function ready()
  local code = trim(jarvis.settings.code)
  if jarvis.store.get("token") and jarvis.store.get("code_mark") == jarvis.md5(code) then return true end
  if code ~= "" then jarvis.store.set("token", nil) end
  return activate()
end

local function connect()
  local ok, problem = ready()
  jarvis.status(ok and "Подключено к OMNIX" or problem)
  return ok, problem
end

--- Запрос от имени колонки. Ключ устарел — один раз получаем новый.
--- Прежний ключ не стираем: доступ могли закрыть на время, тогда он снова заработает.
local function ask(path, body, timeout_ms, sound)
  local ok, problem = ready()
  if not ok then error(problem) end
  local status, data = post(path, body, timeout_ms, sound)
  if status == 401 then
    ok, problem = activate()
    if not ok then error(problem) end
    status, data = post(path, body, timeout_ms, sound)
  end
  if not status then error("Нет связи с сервером OMNIX") end
  return status, data
end

--- «1 час», «3 часа», «5 часов»: число колонка читает вслух.
local function count(n, one, few, many)
  local tail, tens = n % 10, n % 100
  if tail == 1 and tens ~= 11 then return n .. " " .. one end
  if tail >= 2 and tail <= 4 and (tens < 12 or tens > 14) then return n .. " " .. few end
  return n .. " " .. many
end

--- Отказ сервера обычными словами: колонка произнесёт это вслух.
local function refusal(status, data)
  local reason = type(data.error) == "table" and data.error or {}
  if reason.code == "QUOTA_EXCEEDED" then
    local wait = tonumber(reason.retry_after)
    if not wait then return "Запас ответов кончился. Он пополнится сам." end
    local minutes = math.max(1, math.ceil(wait / 60))
    local left = minutes < 60 and count(minutes, "минуту", "минуты", "минут")
      or count(math.ceil(minutes / 60), "час", "часа", "часов")
    return "Запас ответов кончился. Он пополнится примерно через " .. left .. "."
  end
  if status == 402 then return "Подписка OMNIX закончилась." end
  if status == 401 or status == 403 then return "Колонка не подключена к OMNIX. Подключите её в приложении." end
  if status == 413 then return "Слишком длинный вопрос. Скажите короче." end
  if status == 429 then return "Слишком много вопросов подряд. Подождите минуту." end
  return "OMNIX сейчас не отвечает. Повторите чуть позже."
end

-- ---------------------------------------------------------------- разговор

local function tool_lines(tools, room)
  local lines, known = {}, {}
  for _, tool in ipairs(tools or {}) do
    local f = tool["function"] or {}
    if type(f.name) == "string" then
      known[f.name] = true
      local line = "- " .. f.name .. ": " .. cut(f.description, 220)
      local fields = type(f.parameters) == "table" and f.parameters.properties
      if type(fields) == "table" and next(fields) then
        line = line .. " Поля: " .. cut(jarvis.json.encode(fields), 420)
      end
      local size = utf8.len(line) or #line
      if room - size - 1 > 0 then
        room = room - size - 1
        lines[#lines + 1] = line
      end
    end
  end
  return table.concat(lines, "\n"), known
end

--- Разговор колонки в виде, который понимает сервер: подсказка, история и последний вопрос.
local function split(messages)
  local system, turns = {}, {}
  for _, m in ipairs(messages or {}) do
    local text = type(m.content) == "string" and m.content or ""
    if m.role == "system" then
      system[#system + 1] = text
    elseif m.role == "tool" then
      turns[#turns + 1] = { role = "user", content = "Результат действия: " .. cut(text, MESSAGE_MAX) }
    elseif m.role == "assistant" and type(m.tool_calls) == "table" and #m.tool_calls > 0 then
      local names = {}
      for i, call in ipairs(m.tool_calls) do
        local f = call["function"] or {}
        names[i] = '{"tool":"' .. tostring(f.name) .. '","arguments":' .. cut(f.arguments or "{}", 600) .. "}"
      end
      turns[#turns + 1] = { role = "assistant", content = table.concat(names, "\n") }
    elseif text ~= "" then
      turns[#turns + 1] = { role = m.role == "assistant" and "assistant" or "user", content = text }
    end
  end
  local last = table.remove(turns)
  local history = {}
  for i = math.max(1, #turns - HISTORY_MAX + 1), #turns do
    history[#history + 1] = { role = turns[i].role, content = cut(turns[i].content, MESSAGE_MAX) }
  end
  local question = last and last.content or ""
  if last and question:find("^Результат действия: ") then
    question = question .. "\nСкажи человеку, что получилось, одной короткой фразой."
  end
  return table.concat(system, "\n"), history, question
end

--- Действие из ответа сервера. Второе значение: просят то, чего колонка не умеет.
local function tool_call(text, known)
  local start = text:find("{", 1, true)
  local body = start and text:match("^%b{}", start)
  if not body then return nil end
  local ok, value = pcall(jarvis.json.decode, body)
  if not ok or type(value) ~= "table" or type(value.tool) ~= "string" then return nil end
  if not known[value.tool] then return nil, true end
  call_number = call_number + 1
  local arguments = type(value.arguments) == "table" and value.arguments or {}
  return { id = "omnix_" .. call_number, name = value.tool, arguments = jarvis.json.encode(arguments) }
end

local function chat(request)
  local system, history, question = split(request.messages)
  if trim(question) == "" then return "Повторите, пожалуйста." end
  -- Имя помощника на колонке задано в их подсказке; наше — «Омни».
  system = cut(system:gsub("Джарвис", "Омни"), 3500)
  local context, known = system, {}
  if type(request.tools) == "table" and #request.tools > 0 then
    local room = CONTEXT_MAX - (utf8.len(system) or #system) - utf8.len(CALL_RULE) - 4
    local lines
    lines, known = tool_lines(request.tools, room)
    context = system .. "\n\n" .. CALL_RULE .. "\n" .. lines
  end
  local body = { text = cut(question, 7900), source = "VOICE", privacyLevel = "NORMAL", systemContext = context }
  if #history > 0 then body.history = history end

  local status, data = ask("/v1/ai/execute", body, 14000)
  if status ~= 200 or type(data.text) ~= "string" then return refusal(status, data) end
  local text = trim(data.text)
  local call, foreign = tool_call(text, known)
  if call then return { text = "", tool_calls = { call } } end
  if foreign then return "Этого я на колонке не умею." end
  return text ~= "" and text or "Не получилось ответить. Повторите вопрос."
end

local function transcribe(request)
  local audio = request.audio_b64 or ""
  if #audio > AUDIO_MAX then error("Слишком длинная фраза") end
  local body = { audio = audio, prompt = "Омни" }
  if type(request.language) == "string" and #request.language == 2 then body.languageHint = request.language end
  local status, data = ask("/v1/stt/transcribe", body, 15000)
  if status ~= 200 then error(refusal(status, data)) end
  return { text = trim(data.text) }
end

--- Начало длинного ответа: обрываем на конце предложения, а не на полуслове.
local function aloud(text)
  text = trim(text)
  local short = cut(text, SPEECH_MAX)
  if short == text then return text end
  local stop = short:match("^.*()[%.!%?]%s")
  return stop and stop > #short / 3 and short:sub(1, stop) or short
end

local function speak(request)
  local status, data = ask("/v1/station/speak", { text = aloud(request.text) }, 23000, true)
  if status ~= 200 or type(data.audio) ~= "string" then error("Голос OMNIX сейчас не отвечает") end
  return { audio = data.audio, rate = 16000 }
end

return {
  init = function()
    if not connect() and trim(jarvis.settings.code) ~= "" then
      -- После включения колонки сеть появляется не сразу.
      jarvis.timers.after(30000, connect)
    end
  end,
  configure = connect,
  panel_action = function()
    local ok, problem = connect()
    return { message = ok and "Колонка подключена к OMNIX." or problem .. "." }
  end,
  chat = chat,
  transcribe = transcribe,
  speak = speak,
  voices = function() return { { id = "omnix", name = "OMNIX" } } end,
}
