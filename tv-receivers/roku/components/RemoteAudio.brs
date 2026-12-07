sub initRemoteAudio()
    m.remoteAudio = m.top.FindNode("remoteAudio")
    m.remoteAudio.mute = true
    m.remoteAudio.SetHttpAgent(CreateObject("roHttpAgent"))
    m.remoteAudioClock = m.top.FindNode("remoteAudioClock")
    m.remoteAudioLease = m.top.FindNode("remoteAudioLease")
    m.remoteAudioClock.ObserveField("fire", "onRemoteAudioTick")
    m.remoteAudioLease.ObserveField("fire", "onRemoteAudioLease")
    m.remoteConfig = ParseJson(ReadAsciiFile("pkg:/config.json"))
    m.remoteSessionPattern = CreateObject("roRegex", "^[0-9a-f]{32}$", "")
    m.remoteTokenPattern = CreateObject("roRegex", "^tv_[0-9a-f]{32}$", "")
    m.remoteCommand = invalid
    m.remoteLastSession = ""
    m.remoteLastGeneration = -1
    m.remoteStage = "idle"
    m.remotePosition = 0
    m.remoteTarget = 0
    m.remoteTransition = CreateObject("roTimespan")
end sub

function isAudioInteger(value as Dynamic) as Boolean
    kind = type(value)
    return kind = "Integer" or kind = "roInt" or kind = "roInteger"
end function

function validRemoteAudio(command as Dynamic) as Boolean
    if type(command) <> "roAssociativeArray" then return false
    if type(m.remoteConfig) <> "roAssociativeArray" then return false
    if m.remoteConfig.mode <> "live" then return false
    if type(m.remoteConfig.url) <> "roString" and type(m.remoteConfig.url) <> "String" then return false
    if type(m.remoteConfig.token) <> "roString" and type(m.remoteConfig.token) <> "String" then return false
    if not m.remoteTokenPattern.IsMatch(m.remoteConfig.token) then return false
    if Right(m.remoteConfig.url, 17) <> "/v1/display/frame" then return false
    if Left(m.remoteConfig.url, 7) <> "http://" and Left(m.remoteConfig.url, 8) <> "https://" then return false
    if type(command.session) <> "roString" and type(command.session) <> "String" then return false
    if not m.remoteSessionPattern.IsMatch(command.session) then return false
    for each key in ["generation", "seek", "track", "position_ms", "duration_ms"]
        if not isAudioInteger(command[key]) then return false
    end for
    if command.generation < 0 or command.seek < 0 or command.seek > command.generation then return false
    if command.track < 0 or command.track > 999 then return false
    if command.duration_ms <= 0 or command.position_ms < 0 or command.position_ms > command.duration_ms then return false
    if command.mode <> "playing" and command.mode <> "paused" and command.mode <> "stopped" then return false
    if command.format <> "mp3" and command.format <> "mp4" and command.format <> "flac" and command.format <> "es.aac-adts" then return false
    return true
end function

sub stopRemoteAudio()
    m.remoteAudio.mute = true
    m.remoteAudio.control = "stop"
    m.remoteAudioLease.control = "stop"
    m.remoteAudioClock.control = "stop"
    m.remoteCommand = invalid
    m.remoteStage = "idle"
    m.remoteNarrationState = "loading"
    renderTimedNarration(m.remoteNarrationState)
    m.reader.audioReport = invalid
end sub

sub onRemoteAudioLease()
    stopRemoteAudio()
end sub

sub renewRemoteAudioLease()
    m.remoteAudioLease.control = "stop"
    m.remoteAudioLease.control = "start"
end sub

sub applyRemoteAudio(frame as Object)
    command = frame.audio
    if frame.schema <> "fitbaus.display/v1" or not validRemoteAudio(command)
        if m.remoteCommand <> invalid then stopRemoteAudio()
        return
    end if

    if command.session = m.remoteLastSession and command.generation <= m.remoteLastGeneration
        if command.generation = m.remoteLastGeneration and m.remoteCommand <> invalid
            renewRemoteAudioLease()
        end if
        return
    end if

    previous = m.remoteCommand
    sameTrack = false
    sameSeek = false
    if previous <> invalid
        sameTrack = previous.session = command.session and previous.track = command.track and previous.format = command.format
        sameSeek = sameTrack and previous.seek = command.seek
    end if
    if sameSeek and m.remoteStage = "ready"
        captureRemotePosition()
    else if not sameSeek
        m.remotePosition = command.position_ms
    end if
    m.remoteLastSession = command.session
    m.remoteLastGeneration = command.generation
    m.remoteCommand = command
    m.remoteNarrationState = "loading"
    m.reader.audioReport = invalid
    m.remoteAudio.mute = true
    m.remoteTransition.Mark()
    renewRemoteAudioLease()
    m.remoteAudioClock.control = "start"

    if command.mode = "stopped"
        m.remoteStage = "stopping"
        m.remoteAudio.control = "stop"
    else if sameTrack and not sameSeek and m.remoteStage = "ready" and m.remoteAudio.state = "playing" and command.mode = "playing"
        m.remoteTarget = command.position_ms
        m.remoteStage = "in-place-seeking"
        m.remoteAudio.autoplayAfterSeek = true
        m.remoteAudio.seek = m.remoteTarget / 1000.0
        publishRemoteReport("loading")
        return
    else if sameSeek and m.remoteStage = "ready" and command.mode = "paused"
        m.remoteStage = "pausing"
        m.remoteAudio.control = "pause"
    else if sameSeek and m.remoteStage = "ready" and command.mode = "playing"
        if m.remoteAudio.state = "paused"
            m.remoteStage = "resuming"
            m.remoteAudio.control = "resume"
        else if m.remoteAudio.state <> "playing" and m.remoteAudio.state <> "buffering"
            m.remoteStage = "stopping"
            m.remoteAudio.control = "stop"
        end if
    else
        m.remoteStage = "stopping"
        m.remoteAudio.control = "stop"
    end if
    onRemoteAudioTick()
end sub

sub loadRemoteAudio()
    command = m.remoteCommand
    content = CreateObject("roSGNode", "ContentNode")
    base = Left(m.remoteConfig.url, Len(m.remoteConfig.url) - 6)
    content.url = base + "/audio/" + command.session + "/" + command.track.ToStr()
    content.streamFormat = command.format
    content.HttpHeaders = ["Authorization: Bearer " + m.remoteConfig.token]
    if Left(content.url, 8) = "https://"
        content.HttpCertificatesFile = "common:/certs/ca-bundle.crt"
    end if
    if m.remotePosition > 0 then content.PlayStart = m.remotePosition / 1000.0
    m.remoteTarget = m.remotePosition
    m.remoteAudio.content = content
    m.remoteStage = "starting"
    m.remoteTransition.Mark()
    m.remoteAudio.control = "play"
end sub

function readRemotePosition() as Integer
    value = m.remoteAudio.position
    if value = invalid then return m.remotePosition
    if value < 0 then return m.remotePosition
    if value >= m.remoteCommand.duration_ms / 1000.0 then return m.remoteCommand.duration_ms
    result% = value * 1000.0
    return result%
end function

sub captureRemotePosition()
    if m.remoteAudio.position <> invalid
        m.remotePosition = readRemotePosition()
    end if
end sub

sub publishRemoteReport(state as String)
    command = m.remoteCommand
    if command = invalid then return
    m.remoteNarrationState = state
    renderTimedNarration(state)
    m.reader.audioReport = {
        session: command.session,
        report: {
            generation: command.generation,
            track: command.track,
            position_ms: m.remotePosition,
            state: state
        }
    }
end sub

sub failRemoteAudio()
    m.remoteAudio.mute = true
    m.remoteAudio.control = "stop"
    print "FitBaus audio transition failed: stage="; m.remoteStage; " state="; m.remoteAudio.state; " code="; m.remoteAudio.errorCode
    m.remoteStage = "error"
    publishRemoteReport("error")
end sub

function confirmRemoteTarget(state as String) as Boolean
    if state <> "playing" then return false
    value = m.remoteAudio.position
    if value = invalid then return false
    if value < 0 then return false
    position = readRemotePosition()
    if position < m.remoteTarget - 750 or position > m.remoteTarget + 2000 then return false
    m.remotePosition = position
    m.remoteStage = "ready"
    m.remoteAudio.mute = false
    publishRemoteReport("playing")
    return true
end function

sub onRemoteAudioTick()
    if m.remoteCommand = invalid then return
    command = m.remoteCommand
    state = m.remoteAudio.state
    stage = m.remoteStage

    if stage = "error"
        publishRemoteReport("error")
        return
    end if
    if stage = "stopped"
        publishRemoteReport("stopped")
        return
    end if
    if stage = "paused-idle"
        publishRemoteReport("paused")
        return
    end if
    if stage = "finished"
        publishRemoteReport("finished")
        return
    end if

    if stage = "stopping"
        if state = "stopped" or state = "none" or state = "finished" or state = "error"
            if command.mode = "stopped"
                m.remoteStage = "stopped"
                publishRemoteReport("stopped")
            else if command.mode = "paused"
                m.remoteStage = "paused-idle"
                publishRemoteReport("paused")
            else
                loadRemoteAudio()
                publishRemoteReport("loading")
            end if
        else if m.remoteTransition.TotalMilliseconds() >= 20000
            failRemoteAudio()
        else
            publishRemoteReport("loading")
        end if
        return
    end if

    if stage = "in-place-seeking"
        if confirmRemoteTarget(state) then return
        elapsed = m.remoteTransition.TotalMilliseconds()
        if elapsed >= 6000 or (elapsed >= 1000 and (state = "error" or state = "stopped" or state = "finished"))
            print "FitBaus native seek not confirmed; reopening audio within session"
            m.remotePosition = m.remoteTarget
            m.remoteStage = "stopping"
            m.remoteTransition.Mark()
            m.remoteAudio.control = "stop"
        end if
        publishRemoteReport("loading")
        return
    end if

    if stage = "starting" or stage = "seeking"
        if confirmRemoteTarget(state) then return
        elapsed = m.remoteTransition.TotalMilliseconds()
        if elapsed >= 20000 or (elapsed >= 2000 and state = "error")
            failRemoteAudio()
        else
            if stage = "starting" and state = "playing" and m.remoteAudio.position <> invalid
                if m.remoteAudio.position >= 0
                    m.remoteStage = "seeking"
                    m.remoteAudio.autoplayAfterSeek = true
                    m.remoteAudio.seek = m.remoteTarget / 1000.0
                end if
            end if
            publishRemoteReport("loading")
        end if
        return
    end if

    if state = "error" or state = "stopped"
        failRemoteAudio()
        return
    end if
    if state = "finished"
        m.remoteAudio.mute = true
        if stage = "ready" or stage = "pausing" or stage = "resuming"
            m.remotePosition = command.duration_ms
            m.remoteStage = "finished"
            publishRemoteReport("finished")
        else
            failRemoteAudio()
        end if
        return
    end if

    if stage = "pausing"
        if state = "paused"
            captureRemotePosition()
            m.remoteStage = "ready"
            publishRemoteReport("paused")
        else if m.remoteTransition.TotalMilliseconds() >= 20000
            failRemoteAudio()
        else
            publishRemoteReport("loading")
        end if
        return
    end if

    if stage = "resuming"
        if state = "playing"
            m.remoteStage = "ready"
        else if m.remoteTransition.TotalMilliseconds() >= 20000
            failRemoteAudio()
            return
        end if
    end if

    if state = "playing" and command.mode = "playing"
        captureRemotePosition()
        m.remoteAudio.mute = false
        publishRemoteReport("playing")
    else if state = "paused" and command.mode = "paused"
        captureRemotePosition()
        m.remoteAudio.mute = true
        publishRemoteReport("paused")
    else
        m.remoteAudio.mute = true
        publishRemoteReport("loading")
    end if
end sub
