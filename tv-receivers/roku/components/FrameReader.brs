sub init()
    m.top.functionName = "poll"
end sub

function validFrame(frame as Dynamic) as Boolean
    if type(frame) <> "roAssociativeArray" then return false
    if frame.schema <> "fitbaus.roku.demo/v1" then return false
    for each key in ["title", "author", "clock", "narration", "summary", "status"]
        value = frame[key]
        if type(value) <> "roString" and type(value) <> "String" then return false
        if Len(value) > 1024 then return false
    end for
    value = frame.progress
    if type(value) <> "roInt" and type(value) <> "Integer" and type(value) <> "roInteger" then return false
    return value >= 0 and value <= 1000
end function

sub poll()
    config = ParseJson(ReadAsciiFile("pkg:/config.json"))
    if type(config) <> "roAssociativeArray"
        m.top.frame = {state: "error", message: "Missing demo configuration"}
        return
    end if
    if type(config.url) <> "roString" and type(config.url) <> "String"
        m.top.frame = {state: "error", message: "Missing demo address"}
        return
    end if
    while true
        port = CreateObject("roMessagePort")
        transfer = CreateObject("roUrlTransfer")
        transfer.SetMessagePort(port)
        transfer.SetUrl(config.url)
        transfer.AddHeader("Accept", "application/json")
        transfer.AddHeader("Cache-Control", "no-cache")
        frame = invalid
        if transfer.AsyncGetToString()
            event = wait(3000, port)
            if type(event) = "roUrlEvent"
                if event.GetResponseCode() = 200
                    body = event.GetString()
                    if Len(body) <= 8192 then frame = ParseJson(body)
                end if
            else
                transfer.AsyncCancel()
            end if
        end if
        if validFrame(frame)
            frame.state = "ready"
            m.top.frame = frame
        else
            m.top.frame = {state: "error", message: "Demo disconnected. Reconnecting..."}
        end if
        sleep(1000)
    end while
end sub
