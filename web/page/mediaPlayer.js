import { ENV } from '#configs/env.js'
import '../css/mediaPlayer.css'

const apiBase = ENV.BASE_URL.replace(/\/$/, '')
const token = localStorage.getItem('token') || ''
const params = new URLSearchParams(window.location.search)
const fileId = Number(params.get('fileId'))

const $ = (selector) => document.querySelector(selector)
const video = $('#video')
const stageMessage = $('#stage-message')
const stageMessageText = $('#stage-message-text')
const progress = $('#transcode-progress')
const errorMessage = $('#error-message')
const playButton = $('#play-button')
const seekBar = $('#seek-bar')
const audioSelect = $('#audio-select')
const subtitleSelect = $('#subtitle-select')

let activeSessionId = null
let pendingSessionId = null
let hls = null
let activeTracks = { audioTracks: [], subtitleTracks: [] }
let currentTask = 0
let seeking = false
let currentSubtitleStreamIndex = -1
let mediaDuration = 0
let mediaRecoveryAttempts = 0
let historySaveQueue = Promise.resolve()

function apiUrl(path) {
  return `${apiBase}${path}`
}

async function api(path, options = {}) {
  const response = await fetch(apiUrl(path), {
    ...options,
    headers: {
      ...(options.body ? { 'Content-Type': 'application/json' } : {}),
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...options.headers
    }
  })
  const result = await response.json().catch(() => ({}))
  if (!response.ok || result.code !== 0) {
    throw new Error(result.msg || result.message || `请求失败 (${response.status})`)
  }
  return result.data
}

function setBusy(message, percent = 0) {
  stageMessageText.textContent = message
  progress.value = Number(percent) || 0
  progress.hidden = !(message.includes('转码') || message.includes('准备'))
  stageMessage.hidden = false
}

function showError(message) {
  errorMessage.textContent = message
  errorMessage.hidden = false
  stageMessage.hidden = true
}

function clearError() {
  errorMessage.hidden = true
  errorMessage.textContent = ''
}

function trackLabel(track, index) {
  const parts = [track.title, track.language, track.codec, track.channels ? `${track.channels} 声道` : null]
    .filter(Boolean)
  if (track.requiresBurnIn) parts.push('画面字幕')
  return parts.length ? parts.join(' · ') : `轨道 ${index + 1}`
}

function fillTrackOptions(dto) {
  activeTracks = { audioTracks: dto.audioTracks || [], subtitleTracks: dto.subtitleTracks || [] }
  audioSelect.replaceChildren()
  activeTracks.audioTracks.forEach((track, index) => {
    const option = document.createElement('option')
    option.value = track.streamIndex
    option.textContent = trackLabel(track, index)
    option.selected = Number(track.streamIndex) === Number(dto.selectedAudioStreamIndex)
    audioSelect.append(option)
  })
  audioSelect.disabled = activeTracks.audioTracks.length < 2

  subtitleSelect.replaceChildren()
  const off = document.createElement('option')
  off.value = '-1'
  off.textContent = '关闭'
  off.selected = Number(dto.selectedSubtitleStreamIndex) < 0
  subtitleSelect.append(off)
  activeTracks.subtitleTracks.forEach((track, index) => {
    const option = document.createElement('option')
    option.value = track.streamIndex
    option.textContent = trackLabel(track, index)
    option.selected = Number(track.streamIndex) === Number(dto.selectedSubtitleStreamIndex)
    subtitleSelect.append(option)
  })
  subtitleSelect.disabled = activeTracks.subtitleTracks.length === 0
}

async function createSession(audioStreamIndex, subtitleStreamIndex) {
  return api('/media-player/sessions', {
    method: 'POST',
    body: JSON.stringify({ fileId, audioStreamIndex, subtitleStreamIndex })
  })
}

async function pollSession(sessionId, taskId) {
  while (taskId === currentTask) {
    const dto = await api(`/media-player/sessions/${encodeURIComponent(sessionId)}`)
    if (dto.status === 'ready' || dto.status === 'streaming') return dto
    if (dto.status === 'failed') throw new Error(dto.error || '媒体转码失败')
    setBusy(dto.status === 'queued' ? '等待转码任务…' : '正在准备视频…', dto.progress)
    await new Promise(resolve => window.setTimeout(resolve, 1200))
  }
  throw new Error('播放请求已被替换')
}

async function startMedia(audioStreamIndex = null, subtitleStreamIndex = null, resumeAt = null, autoplay = false) {
  const taskId = ++currentTask
  const previousSessionId = activeSessionId
  if (activeSessionId) {
    video.pause()
    await savePlaybackProgress(activeSessionId).catch(error => console.warn('Unable to save playback history before switching tracks', error))
  }
  clearError()
  setBusy('正在读取媒体信息…')

  let created
  try {
    created = await createSession(audioStreamIndex, subtitleStreamIndex)
    pendingSessionId = created.sessionId
    if (taskId !== currentTask) {
      api(`/media-player/sessions/${encodeURIComponent(created.sessionId)}`, { method: 'DELETE' }).catch(() => {})
      if (pendingSessionId === created.sessionId) pendingSessionId = null
      return
    }
    $('#video-title').textContent = params.get('name') || `视频 ${fileId}`
    fillTrackOptions(created)
    const ready = created.status === 'ready' || created.status === 'streaming'
      ? created
      : await pollSession(created.sessionId, taskId)
    if (taskId !== currentTask) return
    fillTrackOptions(ready)
    const targetPosition = resumeAt == null ? Number(ready.resumePositionMs || 0) / 1000 : resumeAt
    attachPlaylist(ready, targetPosition, autoplay)
    activeSessionId = ready.sessionId
    pendingSessionId = null
    if (previousSessionId && previousSessionId !== activeSessionId) {
      api(`/media-player/sessions/${encodeURIComponent(previousSessionId)}`, { method: 'DELETE' }).catch(() => {})
    }
  } catch (error) {
    if (created?.sessionId && created.sessionId !== activeSessionId) {
      api(`/media-player/sessions/${encodeURIComponent(created.sessionId)}`, { method: 'DELETE' }).catch(() => {})
    }
    if (pendingSessionId === created?.sessionId) pendingSessionId = null
    if (taskId === currentTask && error.message !== '播放请求已被替换') showError(error.message)
  }
}

async function attachPlaylist(dto, resumeAt, autoplay) {
  if (hls) {
    hls.destroy()
    hls = null
  }
  video.pause()
  video.removeAttribute('src')
  video.querySelectorAll('track').forEach(track => track.remove())
  video.load()
  currentSubtitleStreamIndex = Number(dto.selectedSubtitleStreamIndex ?? -1)
  mediaDuration = Number(dto.durationMs) > 0 ? Number(dto.durationMs) / 1000 : 0
  seekBar.value = '0'
  seekBar.style.setProperty('--played', '0%')
  seekBar.style.setProperty('--buffered', '0%')
  if (mediaDuration) $('#duration').textContent = formatTime(mediaDuration)
  setBusy('正在打开播放清单…', 100)

  const source = apiUrl(dto.playlistUrl)
  const onMetadata = () => {
    video.removeEventListener('loadedmetadata', onMetadata)
    if (!mediaDuration && Number.isFinite(video.duration) && video.duration > 0) {
      mediaDuration = video.duration
      $('#duration').textContent = formatTime(mediaDuration)
    }
    const duration = effectiveDuration()
    if (resumeAt > 0 && Number.isFinite(duration)) {
      video.currentTime = Math.min(resumeAt, Math.max(0, duration - 0.25))
    }
    if (dto.selectedSubtitleStreamIndex >= 0) addSubtitleTrack(dto.sessionId, dto.selectedSubtitleStreamIndex)
    stageMessage.hidden = true
    if (autoplay) video.play().catch(() => {})
  }
  video.addEventListener('loadedmetadata', onMetadata)

  const isIPhoneSafari = /iPhone|iPad|iPod/i.test(navigator.userAgent)
  const nativeHls = video.canPlayType('application/vnd.apple.mpegurl') !== ''
  if (isIPhoneSafari && nativeHls) {
    video.src = source
    video.load()
  } else {
    try {
      const { default: HlsPlayer } = await import('hls.js')
      if (HlsPlayer.isSupported()) {
        hls = new HlsPlayer({ enableWorker: true, capLevelToPlayerSize: true, startPosition: 0 })
        hls.on(HlsPlayer.Events.ERROR, (event, data) => {
          if (!data.fatal) return
          const browserError = video.error
          const diagnostics = [
            data.error?.message,
            browserError ? `浏览器媒体错误 ${browserError.code}${browserError.message ? `：${browserError.message}` : ''}` : ''
          ].filter(Boolean).join('；')
          console.error('Fatal HLS playback error', {
            type: data.type,
            details: data.details,
            reason: data.reason,
            parent: data.parent,
            sourceBufferName: data.sourceBufferName,
            fragment: data.frag ? { sn: data.frag.sn, url: data.frag.url } : undefined,
            error: data.error,
            videoErrorCode: browserError?.code,
            videoErrorMessage: browserError?.message
          })
          if (data.type === HlsPlayer.ErrorTypes.MEDIA_ERROR && mediaRecoveryAttempts < 1) {
            mediaRecoveryAttempts += 1
            setBusy('播放器遇到媒体错误，正在尝试恢复…', 100)
            hls?.recoverMediaError()
            return
          }
          showError(`${data.details || 'HLS 播放失败'}${diagnostics ? `（${diagnostics}）` : ''}`)
        })
        hls.loadSource(source)
        hls.attachMedia(video)
      } else if (nativeHls) {
        video.src = source
        video.load()
      } else {
        showError('当前浏览器不支持 HLS 播放')
      }
    } catch (error) {
      showError(`无法加载 HLS 播放器：${error.message}`)
    }
  }
}

function addSubtitleTrack(sessionId, streamIndex) {
  video.querySelectorAll('track').forEach(track => track.remove())
  if (Number(streamIndex) < 0) return
  const info = activeTracks.subtitleTracks.find(track => Number(track.streamIndex) === Number(streamIndex))
  if (!info || info.requiresBurnIn) return
  const trackElement = document.createElement('track')
  trackElement.kind = 'subtitles'
  trackElement.label = trackLabel(info, 0)
  trackElement.srclang = info.language || 'und'
  trackElement.src = apiUrl(`/media-player/sessions/${encodeURIComponent(sessionId)}/subtitles/${streamIndex}.vtt`)
  trackElement.default = true
  trackElement.addEventListener('load', () => {
    if (trackElement.track) trackElement.track.mode = 'showing'
  }, { once: true })
  video.append(trackElement)
}

function formatTime(value) {
  if (!Number.isFinite(value) || value < 0) value = 0
  const seconds = Math.floor(value % 60).toString().padStart(2, '0')
  const minutes = Math.floor(value / 60 % 60).toString().padStart(2, '0')
  const hours = Math.floor(value / 3600)
  return hours ? `${hours}:${minutes}:${seconds}` : `${minutes}:${seconds}`
}

function togglePlay() {
  if (video.paused) video.play().catch(error => showError(error.message))
  else video.pause()
}

function effectiveDuration() {
  return mediaDuration || (Number.isFinite(video.duration) && video.duration > 0 ? video.duration : 0)
}

function seekTo(position) {
  const duration = effectiveDuration()
  const target = Math.max(0, Math.min(Number.isFinite(duration) && duration > 0 ? duration - 0.25 : Infinity, position))
  // HLS.js listens to the media element's seeking event and restarts fragment
  // loading at currentTime. Calling stopLoad/startLoad here races that logic.
  video.currentTime = target
}

function updateSeekAppearance(position = video.currentTime) {
  const duration = effectiveDuration()
  if (!Number.isFinite(duration) || duration <= 0) return
  const played = Math.max(0, Math.min(100, position / duration * 100))
  let bufferedEnd = 0
  try {
    for (let i = 0; i < video.buffered.length; i++) {
      bufferedEnd = Math.max(bufferedEnd, video.buffered.end(i))
    }
  } catch (_) {}
  const buffered = Math.max(played, Math.max(0, Math.min(100, bufferedEnd / duration * 100)))
  seekBar.style.setProperty('--played', `${played}%`)
  seekBar.style.setProperty('--buffered', `${buffered}%`)
}

playButton.addEventListener('click', togglePlay)
video.addEventListener('click', togglePlay)
video.addEventListener('play', () => { playButton.textContent = 'Ⅱ'; playButton.setAttribute('aria-label', '暂停') })
video.addEventListener('pause', () => { playButton.textContent = '▶'; playButton.setAttribute('aria-label', '播放') })
video.addEventListener('timeupdate', () => {
  $('#current-time').textContent = formatTime(video.currentTime)
  const duration = effectiveDuration()
  if (!seeking && Number.isFinite(duration) && duration > 0) {
    seekBar.value = String(Math.round(video.currentTime / duration * 1000))
  }
  updateSeekAppearance()
})
video.addEventListener('durationchange', () => {
  if (!mediaDuration && Number.isFinite(video.duration) && video.duration > 0) {
    mediaDuration = video.duration
    $('#duration').textContent = formatTime(mediaDuration)
  }
  updateSeekAppearance()
})
video.addEventListener('progress', () => updateSeekAppearance())
video.addEventListener('loadedmetadata', () => updateSeekAppearance())
video.addEventListener('seeked', () => updateSeekAppearance())
video.addEventListener('waiting', () => { if (!video.paused) setBusy('正在缓冲…', 100) })
video.addEventListener('playing', () => { mediaRecoveryAttempts = 0; stageMessage.hidden = true; clearError() })
video.addEventListener('pause', () => { savePlaybackProgress().catch(error => console.warn('Unable to save playback history', error)) })
video.addEventListener('ended', () => { savePlaybackProgress(activeSessionId, true).catch(error => console.warn('Unable to save completed playback history', error)) })
video.addEventListener('error', () => {
  const mediaError = video.error
  if (!mediaError) return
  window.setTimeout(() => {
    if (video.error === mediaError && video.paused) {
      showError(`视频播放失败（错误 ${mediaError.code}${mediaError.message ? `：${mediaError.message}` : ''}）`)
    }
  }, 1500)
})

seekBar.addEventListener('input', () => {
  seeking = true
  const duration = effectiveDuration()
  if (Number.isFinite(duration)) {
    const previewPosition = Number(seekBar.value) / 1000 * duration
    $('#current-time').textContent = formatTime(previewPosition)
    updateSeekAppearance(previewPosition)
  }
})
seekBar.addEventListener('change', () => {
  const duration = effectiveDuration()
  if (Number.isFinite(duration)) seekTo(Number(seekBar.value) / 1000 * duration)
  seeking = false
})
$('#backward-button').addEventListener('click', () => { seekTo(video.currentTime - 10) })
$('#forward-button').addEventListener('click', () => { seekTo(video.currentTime + 10) })
$('#volume-slider').addEventListener('input', event => { video.volume = Number(event.target.value); video.muted = video.volume === 0 })
$('#speed-select').addEventListener('change', event => { video.playbackRate = Number(event.target.value) })
$('#fullscreen-button').addEventListener('click', () => {
  const target = $('.player-stage')
  if (document.fullscreenElement) document.exitFullscreen?.()
  else (target.requestFullscreen || target.webkitRequestFullscreen)?.call(target)
})
$('#back-button').addEventListener('click', () => window.history.back())

async function savePlaybackProgress(sessionId = activeSessionId, completed = false) {
  if (!sessionId || !Number.isFinite(video.currentTime)) return
  const body = JSON.stringify({
    positionMs: Math.max(0, Math.floor(video.currentTime * 1000)),
    audioStreamIndex: audioSelect.value === '' ? -1 : Number(audioSelect.value),
    subtitleStreamIndex: subtitleSelect.value === '' ? -1 : Number(subtitleSelect.value),
    completed
  })
  historySaveQueue = historySaveQueue.catch(() => {}).then(() => api(`/media-player/sessions/${encodeURIComponent(sessionId)}/history`, {
    method: 'PUT',
    body
  }))
  return historySaveQueue
}

window.setInterval(() => {
  const heartbeatSessionId = pendingSessionId || activeSessionId
  if (heartbeatSessionId) {
    savePlaybackProgress(heartbeatSessionId).catch(error => console.warn('Unable to save playback history', error))
  }
}, 10000)

audioSelect.addEventListener('change', () => {
  if (!activeSessionId) return
  const resumeAt = video.currentTime || 0
  const autoplay = !video.paused
  startMedia(Number(audioSelect.value), Number(subtitleSelect.value), resumeAt, autoplay)
})
subtitleSelect.addEventListener('change', () => {
  if (!activeSessionId) return
  const nextSubtitle = Number(subtitleSelect.value)
  const oldTrack = activeTracks.subtitleTracks.find(track => Number(track.streamIndex) === currentSubtitleStreamIndex)
  const newTrack = activeTracks.subtitleTracks.find(track => Number(track.streamIndex) === nextSubtitle)
  if (oldTrack?.requiresBurnIn || newTrack?.requiresBurnIn) {
    startMedia(Number(audioSelect.value), nextSubtitle, video.currentTime || 0, !video.paused)
  } else {
    currentSubtitleStreamIndex = nextSubtitle
    addSubtitleTrack(activeSessionId, nextSubtitle)
  }
})

document.addEventListener('keydown', event => {
  if (event.target instanceof HTMLInputElement || event.target instanceof HTMLSelectElement) return
  if (event.code === 'Space') { event.preventDefault(); togglePlay() }
  else if (event.code === 'ArrowLeft') seekTo(video.currentTime - 10)
  else if (event.code === 'ArrowRight') seekTo(video.currentTime + 10)
})

window.addEventListener('pagehide', () => {
  if (activeSessionId && Number.isFinite(video.currentTime)) {
    const body = JSON.stringify({
      positionMs: Math.max(0, Math.floor(video.currentTime * 1000)),
      audioStreamIndex: audioSelect.value === '' ? -1 : Number(audioSelect.value),
      subtitleStreamIndex: subtitleSelect.value === '' ? -1 : Number(subtitleSelect.value),
      completed: false
    })
    fetch(apiUrl(`/media-player/sessions/${encodeURIComponent(activeSessionId)}/close`), {
      method: 'POST',
      keepalive: true,
      headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
      body
    }).catch(() => {})
  }
  if (pendingSessionId) {
    fetch(apiUrl(`/media-player/sessions/${encodeURIComponent(pendingSessionId)}`), { method: 'DELETE', keepalive: true }).catch(() => {})
  }
})

if (!token) showError('登录状态已失效，请先登录后再打开播放器')
else if (!Number.isInteger(fileId) || fileId <= 0) showError('播放地址缺少有效的 fileId')
else startMedia()
