sub init()
    m.bookTitle = m.top.FindNode("bookTitle")
    m.bookCover = m.top.FindNode("bookCover")
    m.coverSession = ""
    m.coverSerial = 0
    m.coverReader = m.top.FindNode("coverReader")
    m.coverReader.ObserveField("result", "onCoverResult")
    m.bookCover.ObserveField("loadStatus", "onCoverLoadStatus")
    m.author = m.top.FindNode("author")
    m.clock = m.top.FindNode("clock")
    m.narration = m.top.FindNode("narration")
    m.passageKey = ""
    m.passageText = ""
    m.passageWidth = 1100.0
    m.passageHeight = 306.0
    m.timedNarration = false
    m.timedCuePacket = invalid
    m.remoteNarrationState = "loading"
    m.summary = m.top.FindNode("summary")
    m.summaryWidth = 980.0
    m.summaryHeight = 110.0
    m.summaryX = 150.0
    m.summaryY = 470.0
    m.status = m.top.FindNode("status")
    m.progress = m.top.FindNode("progress")
    m.progressPercent = m.top.FindNode("progressPercent")
    m.progressThumb = m.top.FindNode("progressThumb")
    m.reader = m.top.FindNode("reader")
    initRemoteAudio()
    m.coverReader.control = "RUN"
    m.controlSerial = 0
    m.okHeld = false
    m.playbackFrame = invalid
    m.keepAwake = m.top.FindNode("keepAwake")
    m.awakeTimeout = m.top.FindNode("awakeTimeout")
    m.awakeTimeout.ObserveField("fire", "onAwakeTimeout")
    m.narrationFonts = ["font:LargeSystemFont", "font:ExtraLargeSystemFont", "font:UltraLargeSystemFont", "font:LargestSystemFont"]
    applyNarrationFont()
    m.top.SetFocus(true)
    clearDisplay("Connecting to Fitbaus...")
    m.reader.ObserveField("frame", "onFrame")
    m.reader.control = "RUN"
end sub

sub clearDisplay(message as String)
    m.timedNarration = false
    m.timedCuePacket = invalid
    stopRemoteAudio()
    m.playbackFrame = invalid
    setKeepAwake(false)
    clearBookCover()
    m.bookTitle.text = "FitBaus Audiobooks"
    m.author.text = ""
    m.clock.text = ""
    showPassage("", "")
    showSummary("")
    showProgress(0, false)
    m.status.text = message
end sub

sub onFrame()
    frame = m.reader.frame
    if frame = invalid
        clearDisplay("Waiting for display session")
        return
    end if
    if frame.state <> "ready"
        clearDisplay(frame.message)
        return
    end if
    updateBookCover(frame)
    m.bookTitle.text = frame.title
    m.author.text = frame.author
    m.clock.text = frame.clock
    m.timedNarration = frame.schema = "fitbaus.display/v1" and frame.DoesExist("timed_cues")
    m.timedCuePacket = invalid
    if m.timedNarration
        if validTimedCues(frame.timed_cues) then m.timedCuePacket = frame.timed_cues
    else
        scope = frame.title + "|" + frame.author
        if type(frame.control) = "roAssociativeArray" then scope = frame.control.session
        showPassage(frame.narration, scope)
    end if
    showSummary(frame.summary)
    showProgress(frame.progress, true)
    m.status.text = frame.status
    applyRemoteAudio(frame)
    renderTimedNarration(m.remoteNarrationState)
    m.playbackFrame = invalid
    if frame.schema = "fitbaus.display/v1" and type(frame.control) = "roAssociativeArray"
        m.playbackFrame = frame
    end if
    active = false
    if frame.schema = "fitbaus.display/v1"
        active = frame.status = "PLAYING" or frame.status = "BUFFERING"
    else if frame.schema = "fitbaus.roku.demo/v1"
        active = Left(frame.status, 9) = "LIVE DEMO"
    end if
    setKeepAwake(active)
end sub

sub applyNarrationFont()
    level = m.top.narrationFontLevel
    if level < 0 or level >= m.narrationFonts.Count() then level = 0
    m.narration.font = m.narrationFonts[level]
    layoutPassage()
end sub

function onKeyEvent(key as String, press as Boolean) as Boolean
    if key = "OK"
        if not press
            m.okHeld = false
        else if not m.okHeld
            m.okHeld = true
            requestPlaybackControl()
        end if
        return true
    end if
    if key <> "up" and key <> "down" then return false
    if press
        level = m.top.narrationFontLevel
        if key = "up" and level < m.narrationFonts.Count() - 1
            m.top.narrationFontLevel = level + 1
        else if key = "down" and level > 0
            m.top.narrationFontLevel = level - 1
        end if
    end if
    return true
end function

sub setKeepAwake(active as Boolean)
    m.awakeTimeout.control = "stop"
    if m.keepAwake.disableScreenSaver <> active
        m.keepAwake.disableScreenSaver = active
    end if
    if active then m.awakeTimeout.control = "start"
end sub

sub onAwakeTimeout()
    clearDisplay("Display connection lost. Reconnecting...")
end sub

sub showSummary(text as String)
    if text = m.summary.text then return
    m.summary.text = text
    m.summary.width = m.summaryWidth
    m.summary.scale = [1.0, 1.0]
    m.summary.translation = [m.summaryX, m.summaryY]
    if text = "" then return

    bounds = m.summary.localBoundingRect()
    factor = 1.0
    if bounds.height > m.summaryHeight
        lower = 0.25
        upper = 1.0
        for attempt = 1 to 8
            candidate = (lower + upper) / 2.0
            m.summary.width = m.summaryWidth / candidate
            bounds = m.summary.localBoundingRect()
            if bounds.height * candidate <= m.summaryHeight
                lower = candidate
            else
                upper = candidate
            end if
        end for
        factor = lower
        m.summary.width = m.summaryWidth / factor
        bounds = m.summary.localBoundingRect()
        if bounds.height * factor > m.summaryHeight
            factor = m.summaryHeight / bounds.height
        end if
    end if

    m.summary.scale = [factor, factor]
    m.summary.translation = [
        m.summaryX + (m.summaryWidth - m.summary.width * factor) / 2.0,
        m.summaryY + (m.summaryHeight - bounds.height * factor) / 2.0
    ]
end sub

sub requestPlaybackControl()
    frame = m.playbackFrame
    if frame = invalid then return
    if frame.status <> "PLAYING" and frame.status <> "BUFFERING" and frame.status <> "PAUSED" then return
    m.controlSerial = m.controlSerial + 1
    m.reader.playbackCommand = {
        serial: m.controlSerial,
        session: frame.control.session,
        epoch: frame.control.epoch,
        playing: frame.status = "PAUSED"
    }
end sub

function validTimedCues(packet as Dynamic) as Boolean
    if type(packet) <> "roAssociativeArray" then return false
    if packet.Count() <> 3 then return false
    if not isAudioInteger(packet.track) or not isAudioInteger(packet.seek) then return false
    if packet.track < 0 or packet.track > 999 or packet.seek < 0 then return false
    if type(packet.rows) <> "roArray" then return false
    if packet.rows.Count() > 12 then return false
    previousEnd = 0
    for each cue in packet.rows
        if type(cue) <> "roAssociativeArray" then return false
        if cue.Count() <> 3 then return false
        if not isAudioInteger(cue.start_ms) or not isAudioInteger(cue.end_ms) then return false
        if cue.start_ms < previousEnd or cue.end_ms <= cue.start_ms then return false
        if type(cue.text) <> "roString" and type(cue.text) <> "String" then return false
        if Len(cue.text) = 0 or Len(cue.text) > 1200 then return false
        previousEnd = cue.end_ms
    end for
    return true
end function

sub renderTimedNarration(state as String)
    if not m.timedNarration then return
    text = "…"
    key = ""
    packet = m.timedCuePacket
    command = m.remoteCommand
    if packet <> invalid and command <> invalid
        if packet.track = command.track and packet.seek = command.seek
            if state = "playing" or state = "paused"
                position = m.remotePosition
                for each cue in packet.rows
                    if position < cue.start_ms then exit for
                    if position < cue.end_ms and cue.end_ms <= command.duration_ms
                        text = cue.text
                        key = command.session + ":" + command.track.ToStr() + ":" + command.seek.ToStr() + ":" + cue.start_ms.ToStr() + ":" + cue.end_ms.ToStr()
                        exit for
                    end if
                end for
            end if
        end if
    end if
    showPassage(text, key)
end sub

sub showPassage(text as String, key as String)
    if key = m.passageKey and text = m.passageText then return
    m.passageKey = key
    m.passageText = text
    m.narration.text = text
    layoutPassage()
end sub

sub layoutPassage()
    m.narration.width = m.passageWidth
    m.narration.scale = [1.0, 1.0]
    m.narration.translation = [0.0, 0.0]
    if m.passageText = "" then return

    bounds = m.narration.localBoundingRect()
    factor = 1.0
    if bounds.height > m.passageHeight or bounds.width > m.passageWidth
        lower = 0.25
        upper = 1.0
        for attempt = 1 to 8
            candidate = (lower + upper) / 2.0
            m.narration.width = m.passageWidth / candidate
            bounds = m.narration.localBoundingRect()
            if bounds.height * candidate <= m.passageHeight and bounds.width * candidate <= m.passageWidth
                lower = candidate
            else
                upper = candidate
            end if
        end for
        factor = lower
        m.narration.width = m.passageWidth / factor
        bounds = m.narration.localBoundingRect()
        if bounds.height * factor > m.passageHeight
            factor = m.passageHeight / bounds.height
        end if
        if bounds.width * factor > m.passageWidth
            factor = m.passageWidth / bounds.width
        end if
    end if

    m.narration.scale = [factor, factor]
    width = m.narration.width
    if bounds.width > width then width = bounds.width
    m.narration.translation = [
        (m.passageWidth - width * factor) / 2.0,
        (m.passageHeight - bounds.height * factor) / 2.0
    ]
end sub

sub restoreHeaderWidth()
    m.bookTitle.translation = [72,40]
    m.bookTitle.width = 812
    m.author.translation = [72,88]
    m.author.width = 812
end sub

sub clearBookCover()
    if m.coverSession <> ""
        m.coverSerial = m.coverSerial + 1
        m.coverReader.request = {serial: m.coverSerial, session: ""}
    end if
    m.coverSession = ""
    m.bookCover.visible = false
    m.bookCover.uri = ""
    restoreHeaderWidth()
end sub

sub updateBookCover(frame as Object)
    if frame.schema <> "fitbaus.display/v1" or frame.cover_available <> true
        if m.coverSession <> "" then clearBookCover()
        return
    end if
    if not validRemoteAudio(frame.audio)
        if m.coverSession <> "" then clearBookCover()
        return
    end if
    session = frame.audio.session
    if session = m.coverSession then return
    clearBookCover()
    m.coverSession = session
    m.coverSerial = m.coverSerial + 1
    m.coverReader.request = {serial: m.coverSerial, session: session}
end sub

sub onCoverResult()
    result = m.coverReader.result
    if type(result) <> "roAssociativeArray" then return
    if result.serial <> m.coverSerial or result.session <> m.coverSession or m.coverSession = "" then return
    if result.uri = ""
        restoreHeaderWidth()
        return
    end if
    m.bookTitle.translation = [160,40]
    m.bookTitle.width = 724
    m.author.translation = [160,88]
    m.author.width = 724
    m.bookCover.visible = true
    m.bookCover.uri = result.uri
end sub

sub onCoverLoadStatus()
    if m.bookCover.loadStatus = "failed" and m.coverSession <> ""
        print "FitBaus cover image decode failed"
        m.bookCover.visible = false
        restoreHeaderWidth()
    end if
end sub

sub showProgress(value as Integer, active as Boolean)
    if value < 0 then value = 0
    if value > 1000 then value = 1000
    filled = 1136.0 * value / 1000.0
    m.progress.width = filled
    whole = Int(value / 10)
    text = whole.ToStr() + "%"
    if m.progressPercent.text <> text then m.progressPercent.text = text
    m.progressThumb.translation = [52.0 + filled, 642.5]
    m.progressThumb.visible = active
end sub
