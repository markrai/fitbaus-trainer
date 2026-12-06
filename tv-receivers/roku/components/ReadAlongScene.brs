sub init()
    m.bookTitle = m.top.FindNode("bookTitle")
    m.author = m.top.FindNode("author")
    m.clock = m.top.FindNode("clock")
    m.narration = m.top.FindNode("narration")
    m.summary = m.top.FindNode("summary")
    m.status = m.top.FindNode("status")
    m.progress = m.top.FindNode("progress")
    m.reader = m.top.FindNode("reader")
    clearDisplay("Connecting to local demo...")
    m.reader.ObserveField("frame", "onFrame")
    m.reader.control = "RUN"
end sub

sub clearDisplay(message as String)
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
end sub
