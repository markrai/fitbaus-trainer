sub init()
    m.top.functionName = "poll"
end sub

function validFrame(frame as Dynamic, schema as String) as Boolean
    if type(frame) <> "roAssociativeArray" then return false
    if frame.schema <> schema then return false
    for each key in ["title", "author", "clock", "narration", "summary", "status"]
        value = frame[key]
        if type(value) <> "roString" and type(value) <> "String" then return false
        limit = 1024
        if key = "narration" and schema = "fitbaus.display/v1" then limit = 1200
        if Len(value) > limit then return false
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
    live = false
    if type(config.mode) = "roString" or type(config.mode) = "String"
        live = config.mode = "live"
    end if
    schema = "fitbaus.roku.demo/v1"
    waiting = "Demo disconnected. Reconnecting..."
    if live
        if type(config.token) <> "roString" and type(config.token) <> "String"
            m.top.frame = {state: "error", message: "Missing receiver configuration"}
            return
        end if
        schema = "fitbaus.display/v1"
        waiting = "Waiting for Fitbaus Trainer | Roku " + config.label
    end if
    lastSerial = 0
    lastFrame = invalid
    while true
        command = m.top.playbackCommand
        if live and type(command) = "roAssociativeArray"
            if command.serial <> lastSerial
                lastSerial = command.serial
                if lastFrame <> invalid
                    if type(lastFrame.control) = "roAssociativeArray"
                        if command.session = lastFrame.control.session and command.epoch = lastFrame.control.epoch
                            sendPlaybackControl(config, command)
                        end if
                    end if
                end if
            end if
        end if
        report = m.top.audioReport
        if live and type(report) = "roAssociativeArray" and lastFrame <> invalid
            if type(lastFrame.audio) = "roAssociativeArray"
                if report.session = lastFrame.audio.session and report.report.generation = lastFrame.audio.generation
                    sendReceiverPost(config, "/audio-report", report)
                end if
            end if
        end if
        port = CreateObject("roMessagePort")
        transfer = CreateObject("roUrlTransfer")
        transfer.SetMessagePort(port)
        transfer.SetUrl(config.url)
        if Left(config.url, 8) = "https://"
            transfer.SetCertificatesFile("common:/certs/ca-bundle.crt")
            transfer.EnablePeerVerification(true)
            transfer.EnableHostVerification(true)
        end if
        if live
            transfer.AddHeader("Authorization", "Bearer " + config.token)
            transfer.AddHeader("X-Fitbaus-Receiver", "roku-v1")
            transfer.AddHeader("X-Fitbaus-Audio-Receiver", "v1")
            transfer.AddHeader("X-Fitbaus-Long-Passages", "v1")
        end if
        transfer.AddHeader("Accept", "application/json")
        transfer.AddHeader("Cache-Control", "no-cache")
        frame = invalid
        waitingForTrainer = false
        if transfer.AsyncGetToString()
            event = wait(3000, port)
            if type(event) = "roUrlEvent"
                if live and event.GetResponseCode() = 404 then waitingForTrainer = true
                if event.GetResponseCode() = 200
                    body = event.GetString()
                    limit = 8192
                    if live then limit = 24000
                    if Len(body) <= limit then frame = ParseJson(body)
                end if
            else
                transfer.AsyncCancel()
            end if
        end if
        if validFrame(frame, schema)
            frame.state = "ready"
            lastFrame = frame
            m.top.frame = frame
        else
            lastFrame = invalid
            if waitingForTrainer or not live
                m.top.frame = {state: "error", message: waiting}
            else
                m.top.frame = {state: "error", message: "Transcriber unavailable. Reconnecting..."}
            end if
        end if
        sleep(1000)
    end while
end sub

sub sendPlaybackControl(config as Object, command as Object)
    sendReceiverPost(config, "/control", {session: command.session, epoch: command.epoch, playing: command.playing})
end sub

sub sendReceiverPost(config as Object, endpoint as String, payload as Object)
    suffix = "/frame"
    if Right(config.url, Len(suffix)) <> suffix then return
    port = CreateObject("roMessagePort")
    transfer = CreateObject("roUrlTransfer")
    transfer.SetMessagePort(port)
    transfer.SetUrl(Left(config.url, Len(config.url) - Len(suffix)) + endpoint)
    if Left(config.url, 8) = "https://"
        transfer.SetCertificatesFile("common:/certs/ca-bundle.crt")
        transfer.EnablePeerVerification(true)
        transfer.EnableHostVerification(true)
    end if
    transfer.AddHeader("Authorization", "Bearer " + config.token)
    transfer.AddHeader("Content-Type", "application/json")
    transfer.AddHeader("Accept", "application/json")
    body = FormatJson(payload)
    if transfer.AsyncPostFromString(body)
        event = wait(1500, port)
        if type(event) <> "roUrlEvent" then transfer.AsyncCancel()
    end if
end sub
