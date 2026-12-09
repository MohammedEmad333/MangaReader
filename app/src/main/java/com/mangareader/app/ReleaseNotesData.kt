package com.mangareader.app

/**
 * Immutable release-note data, newest first.
 *
 * Split into bounded data chunks so changelog maintenance does not keep growing
 * one monolithic Kotlin source file. Filtering/query behavior belongs in Changelog.
 */
internal val releaseNotes: List<ReleaseNote> =
    releaseNotes340To340 +
    releaseNotes339To339 +
    releaseNotes338To338 +
    releaseNotes337To337 +
    releaseNotes336To336 +
    releaseNotes335To335 +
    releaseNotes334To334 +
    releaseNotes333To333 +
    releaseNotes332To332 +
    releaseNotes331To331 +
    releaseNotes330To330 +
    releaseNotes329To329 +
    releaseNotes328To328 +
    releaseNotes327To327 +
    releaseNotes326To326 +
    releaseNotes325To325 +
    releaseNotes324To324 +
    releaseNotes323To323 +
    releaseNotes322To322 +
    releaseNotes321To321 +
    releaseNotes320To320 +
    releaseNotes319To319 +
    releaseNotes318To318 +
    releaseNotes317To317 +
    releaseNotes316To316 +
    releaseNotes315To315 +
    releaseNotes314To314 +
    releaseNotes313To313 +
    releaseNotes312To312 +
    releaseNotes311To311 +
    releaseNotes310To310 +
    releaseNotes309To309 +
    releaseNotes308To308 +
    releaseNotes307To307 +
    releaseNotes306To306 +
    releaseNotes305To305 +
    releaseNotes304To304 +
    releaseNotes303To303 +
    releaseNotes302To302 +
    releaseNotes301To301 +
    releaseNotes300To300 +
    releaseNotes299To299 +
    releaseNotes298To298 +
    releaseNotes297To297 +
    releaseNotes296To296 +
    releaseNotes295To295 +
    releaseNotes294To294 +
    releaseNotes293To293 +
    releaseNotes292To292 +
    releaseNotes291To291 +
    releaseNotes290To290 +
    releaseNotes289To289 +
    releaseNotes288To288 +
    releaseNotes287To287 +
    releaseNotes286To286 +
    releaseNotes285To285 +
    releaseNotes284To284 +
    releaseNotes283To283 +
    releaseNotes282To282 +
    releaseNotes281To281 +
    releaseNotes280To280 +
    releaseNotes279To279 +
    releaseNotes278To278 +
    releaseNotes277To277 +
    releaseNotes276To276 +
    releaseNotes275To275 +
    releaseNotes274To274 +
    releaseNotes273To273 +
    releaseNotes272To272 +
    releaseNotes258To258 +
    releaseNotes209To183 +
    releaseNotes182To156 +
    releaseNotes155To119 +
    releaseNotes118To92 +
    releaseNotes91To79 +
    releaseNotes78To67 +
    releaseNotes65To52
