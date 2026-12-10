package com.omnix.assistant.presentation.launch

import com.omnix.assistant.core.license.LicenseRefreshResult

/**
 * Держит ли экран «Сервер не отвечает» после проверки лицензии на запуске.
 *
 * Кэш на диске продукт не открывает: открывает только вердикт сервера,
 * полученный в этом процессе (или офлайн-льгота LicenseManager). Если такой
 * вердикт уже есть ([verifiedInProcess] — пересоздание экрана после смены
 * языка, повторное открытие при живой голосовой службе), неответ сервера
 * при повторной проверке не запирает приложение. Явные вердикты
 * (Expired/Revoked/Invalid/Unauthorized) запирают через licenseFlow, а не здесь.
 */
internal fun licenceGateBlocks(verifiedInProcess: Boolean, result: LicenseRefreshResult): Boolean =
    !verifiedInProcess &&
        (result is LicenseRefreshResult.ServiceUnavailable || result is LicenseRefreshResult.RateLimited)
