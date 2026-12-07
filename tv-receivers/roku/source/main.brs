sub Main()
    screen = CreateObject("roSGScreen")
    port = CreateObject("roMessagePort")
    screen.SetMessagePort(port)
    scene = screen.CreateScene("ReadAlongScene")
    registry = CreateObject("roRegistrySection", "fitbaus_readalong")
    levels = ["0", "1", "2", "3"]
    saved = registry.Read("narration_font_level")
    for index = 0 to levels.Count() - 1
        if saved = levels[index] then scene.narrationFontLevel = index
    end for
    scene.ObserveField("narrationFontLevel", port)
    screen.Show()
    while true
        message = wait(0, port)
        if type(message) = "roSGScreenEvent"
            if message.IsScreenClosed() then return
        else if type(message) = "roSGNodeEvent"
            if message.GetField() = "narrationFontLevel"
                level = message.GetData()
                if level >= 0 and level < levels.Count()
                    if registry.Write("narration_font_level", levels[level])
                        registry.Flush()
                    end if
                end if
            end if
        end if
    end while
end sub
