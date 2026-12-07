sub init()
    m.bookTitle = m.top.FindNode("bookTitle")
    m.author = m.top.FindNode("author")
    m.clock = m.top.FindNode("clock")
    m.narration = m.top.FindNode("narration")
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
    m.reader = m.top.FindNode("reader")
    initRemoteAudio()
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
    m.bookTitle.text = "FITBAUS READ ALONG TV"
    m.author.text = ""
    m.clock.text = ""
    m.narration.text = ""
    showSummary("")
    m.progress.width = 0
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
    m.bookTitle.text = frame.title
    m.author.text = frame.author
    m.clock.text = frame.clock
    m.timedNarration = frame.schema = "fitbaus.display/v1" and frame.DoesExist("timed_cues")
    m.timedCuePacket = invalid
    if m.timedNarration
        if validTimedCues(frame.timed_cues) then m.timedCuePacket = frame.timed_cues
    else
        m.narration.text = frame.narration
    end if
    showSummary(frame.summary)
    m.progress.width = 1136 * frame.progress / 1000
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
        if Len(cue.text) = 0 or Len(cue.text) > 1920 then return false
        previousEnd = cue.end_ms
    end for
    return true
end function

sub renderTimedNarration(state as String)
    if not m.timedNarration then return
    text = "…"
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
                        exit for
                    end if
                end for
            end if
        end if
    end if
    if m.narration.text <> text then m.narration.text = text
end sub
