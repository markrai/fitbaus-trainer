sub init()
    m.bookTitle = m.top.FindNode("bookTitle")
    m.author = m.top.FindNode("author")
    m.clock = m.top.FindNode("clock")
    m.narration = m.top.FindNode("narration")
    m.summary = m.top.FindNode("summary")
    m.status = m.top.FindNode("status")
    m.progress = m.top.FindNode("progress")
    m.reader = m.top.FindNode("reader")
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
    setKeepAwake(false)
    m.bookTitle.text = "FITBAUS READ ALONG TV"
    m.author.text = ""
    m.clock.text = ""
    m.narration.text = ""
    m.summary.text = ""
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
    m.narration.text = frame.narration
    m.summary.text = frame.summary
    m.progress.width = 1136 * frame.progress / 1000
    m.status.text = frame.status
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
