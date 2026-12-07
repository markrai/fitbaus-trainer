sub init()
    m.top.functionName = "readCovers"
end sub

sub readCovers()
    config = ParseJson(ReadAsciiFile("pkg:/config.json"))
    if type(config) <> "roAssociativeArray" then return
    if config.mode <> "live" then return
    if type(config.url) <> "roString" and type(config.url) <> "String" then return
    if type(config.token) <> "roString" and type(config.token) <> "String" then return
    sessionPattern = CreateObject("roRegex", "^[0-9a-f]{32}$", "")
    tokenPattern = CreateObject("roRegex", "^tv_[0-9a-f]{32}$", "")
    if not tokenPattern.IsMatch(config.token) then return
    if Right(config.url, 17) <> "/v1/display/frame" then return
    if Left(config.url, 7) <> "http://" and Left(config.url, 8) <> "https://" then return

    fs = CreateObject("roFileSystem")
    lastSerial = -1
    currentFile = ""
    while true
        request = m.top.request
        if type(request) = "roAssociativeArray"
            if request.serial <> lastSerial
                lastSerial = request.serial
                if currentFile <> "" then fs.Delete(currentFile)
                currentFile = ""
                if type(request.session) = "roString" or type(request.session) = "String"
                    if sessionPattern.IsMatch(request.session)
                        for attempt = 1 to 3
                            if not coverRequestCurrent(request) then exit for
                            result = downloadCover(config, request, fs)
                            if not coverRequestCurrent(request)
                                if result.uri <> "" then fs.Delete(result.uri)
                                exit for
                            end if
                            if result.uri <> ""
                                currentFile = result.uri
                                m.top.result = result
                                exit for
                            end if
                            print "FitBaus cover download failed, attempt "; attempt; ", status "; result.status
                            if attempt = 3
                                m.top.result = result
                            else
                                delay = attempt * 8
                                for tick = 1 to delay
                                    if not coverRequestCurrent(request) then exit for
                                    sleep(250)
                                end for
                            end if
                        end for
                    end if
                end if
            end if
        end if
        sleep(250)
    end while
end sub

function coverRequestCurrent(request as Object) as Boolean
    current = m.top.request
    if type(current) <> "roAssociativeArray" then return false
    return current.serial = request.serial and current.session = request.session
end function

function downloadCover(config as Object, request as Object, fs as Object) as Object
    result = {serial: request.serial, session: request.session, uri: "", status: -1}
    prefix = "tmp:/fitbaus-cover-" + request.serial.ToStr()
    partial = prefix + ".part"
    fs.Delete(partial)
    port = CreateObject("roMessagePort")
    transfer = CreateObject("roUrlTransfer")
    transfer.SetMessagePort(port)
    transfer.SetUrl(Left(config.url, Len(config.url) - 6) + "/cover/" + request.session)
    if Left(config.url, 8) = "https://"
        transfer.SetCertificatesFile("common:/certs/ca-bundle.crt")
        transfer.EnablePeerVerification(true)
        transfer.EnableHostVerification(true)
    end if
    if not transfer.AddHeader("Authorization", "Bearer " + config.token) then return result
    transfer.AddHeader("Accept", "image/jpeg, image/png")
    transfer.AddHeader("Cache-Control", "no-cache")
    if transfer.AsyncGetToFile(partial)
        event = wait(5000, port)
        if type(event) = "roUrlEvent"
            result.status = event.GetResponseCode()
            if result.status = 200
                headers = event.GetResponseHeaders()
                kind = ""
                if type(headers) = "roAssociativeArray"
                    for each key in headers
                        if LCase(key) = "content-type" then kind = LCase(headers[key])
                    end for
                end if
                extension = ""
                if kind = "image/jpeg" then extension = ".jpg"
                if kind = "image/png" then extension = ".png"
                info = fs.Stat(partial)
                if extension <> "" and type(info) = "roAssociativeArray"
                    if info.size > 0 and info.size <= 262144
                        target = prefix + extension
                        fs.Delete(target)
                        if fs.Rename(partial, target)
                            result.uri = target
                        end if
                    end if
                end if
            end if
        else
            transfer.AsyncCancel()
        end if
    end if
    fs.Delete(partial)
    return result
end function
