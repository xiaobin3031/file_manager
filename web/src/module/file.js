import { request } from '#utils/request.js'
import { $, $$ } from '#utils/dom.js'
import { buildFileDom } from '#modules/fileDom.js'

let currentFiles = []
let currentFoldId = void 0
const scrollPositions = new Map()
const folderParents = new Map()
const folderChildren = new Map()
const folderSignatures = new Map()

const getFolderKey = (foldId) => String(foldId ?? 0)

export const rememberCurrentScroll = () => {
  if (currentFoldId === undefined) return
  const $section = $('section')
  if ($section) scrollPositions.set(getFolderKey(currentFoldId), $section.scrollTop)
}

const clearFolderTreeScroll = (foldId) => {
  const pending = [getFolderKey(foldId)]
  const visited = new Set()
  while (pending.length > 0) {
    const key = pending.pop()
    if (visited.has(key)) continue
    visited.add(key)
    scrollPositions.delete(key)
    for (const childKey of folderChildren.get(key) || []) pending.push(childKey)
  }
}

export const setFils = (files) => {
  currentFiles = files
}

export const getFiles = (files) => {
  return currentFiles
}

export const loadDirs = async () => {
  rememberCurrentScroll()
  let dirs = await request('/ftp/listDirs')
  refreshDirs(dirs)
}

export const refreshDirs = (dirs) => {
  if (!dirs) return
  const files = dirs.files || []
  const nextFoldId = dirs.currentFoldId ?? 0
  const foldKey = getFolderKey(nextFoldId)
  const signature = JSON.stringify(files.map(file => [file.id, file.fileFlag, file.name, file.sort]))
  const previousSignature = folderSignatures.get(foldKey)
  if (previousSignature !== undefined && previousSignature !== signature) {
    clearFolderTreeScroll(nextFoldId)
  }

  const children = files.filter(file => !file.fileFlag && file.id != null).map(file => getFolderKey(file.id))
  for (const oldChild of folderChildren.get(foldKey) || []) {
    if (!children.includes(oldChild) && folderParents.get(oldChild) === foldKey) {
      folderParents.delete(oldChild)
    }
  }
  folderChildren.set(foldKey, children)
  for (const childKey of children) folderParents.set(childKey, foldKey)
  folderSignatures.set(foldKey, signature)

  currentFiles = files
  currentFoldId = nextFoldId
  const $app = $('#app')
  while($app.firstChild) {
    $app.removeChild($app.firstChild)
  }

  renderFileGroups(files, $app)
  changeCheckOpsStatus()

  const $section = $('section')
  if ($section) $section.scrollTop = scrollPositions.get(foldKey) || 0

  if(dirs.path) {
    const breadText = dirs.path.map(p => {
      return `<span class="path">${p}</span>`
    })
    $('.bread-path', $('#bread')).innerHTML = `/${breadText.join('/')}`
  }
  $$('span.path:not(:last-child)').forEach($path => {
    $path.addEventListener('click', async (e) => {
      rememberCurrentScroll()
      const res = await request('/ftp/changeDir', {
        method: 'POST',
        body: {
            dirName: e.currentTarget.textContent
        }
      })
      refreshDirs(res)
    })
  })
}

const fileGroup = (file) => {
  if (!file.fileFlag) return 'folders'
  const name = String(file.name || '').trim()
  const dotIndex = name.lastIndexOf('.')
  const extension = dotIndex > 0 && dotIndex < name.length - 1 ? name.slice(dotIndex + 1).toLowerCase() : ''
  if (['mp4', 'mkv', 'avi', 'ts', 'mov', 'm4v', 'webm', 'wmv', 'flv', 'mpg', 'mpeg', 'm2ts'].includes(extension)) return 'videos'
  if (['srt', 'ass', 'ssa', 'vtt', 'sub', 'idx', 'smi'].includes(extension)) return 'subtitles'
  if (['jpg', 'jpeg', 'png', 'gif', 'webp', 'bmp', 'svg', 'heic', 'tif', 'tiff'].includes(extension)) return 'images'
  return extension ? `extension:${extension}` : 'no-extension'
}

const groupLabels = {
  folders: '文件夹',
  videos: '视频',
  subtitles: '字幕',
  images: '图片',
}

const renderFileGroups = (files, $app) => {
  const fixedGroups = ['folders', 'subtitles', 'images', 'videos']
  const groups = new Map(fixedGroups.map(key => [key, []]))
  files.forEach(file => {
    const key = fileGroup(file)
    if (!groups.has(key)) groups.set(key, [])
    groups.get(key).push(file)
  })
  const extensionGroups = Array.from(groups.keys())
    .filter(key => key.startsWith('extension:'))
    .sort((a, b) => a.localeCompare(b, 'en'))
  const orderedGroups = [
    'folders',
    'subtitles',
    'images',
    ...extensionGroups,
    'videos',
    ...(groups.has('no-extension') ? ['no-extension'] : [])
  ].filter(key => groups.get(key)?.length)
  orderedGroups.forEach((key, groupIndex) => {
    const items = groups.get(key)
    const $group = document.createElement('div')
    $group.className = 'file-group'
    $group.dataset.groupKey = key
    const $heading = document.createElement('div')
    $heading.className = 'file-group-heading'
    const $check = document.createElement('input')
    $check.type = 'checkbox'
    $check.className = 'file-group-check'
    $check.setAttribute('aria-label', `全选${groupLabels[key]}`)
    $check.addEventListener('change', () => {
      $group.querySelectorAll('.file-item').forEach(item => item.classList.toggle('selected', $check.checked))
      changeCheckOpsStatus()
    })
    const $toggle = document.createElement('button')
    $toggle.type = 'button'
    $toggle.className = 'file-group-toggle'
    const expandedByDefault = orderedGroups.length === 1 || (key === 'folders' && groupIndex === 0)
    $toggle.setAttribute('aria-expanded', String(expandedByDefault))
    $toggle.setAttribute('aria-controls', `file-group-content-${groupIndex}`)
    const $label = document.createElement('span')
    const label = groupLabels[key] || (key === 'no-extension' ? '无扩展名' : `.${key.slice('extension:'.length)}`)
    $label.textContent = `${label} · ${items.length}`
    $toggle.appendChild($label)
    const $items = document.createElement('div')
    $items.className = 'file-group-items'
    $items.id = `file-group-content-${groupIndex}`
    $items.hidden = !expandedByDefault
    $group.classList.toggle('collapsed', !expandedByDefault)
    $toggle.addEventListener('click', () => {
      const expanded = $toggle.getAttribute('aria-expanded') === 'true'
      $toggle.setAttribute('aria-expanded', String(!expanded))
      $items.hidden = expanded
      $group.classList.toggle('collapsed', expanded)
    })
    items.forEach(file => $items.appendChild(buildFileDom(file, currentFiles)))
    $heading.append($check, $toggle)
    $group.append($heading, $items)
    $app.appendChild($group)
  })
}

export const updateGroupCheckStatus = () => {
  $$('#app .file-group').forEach(group => {
    const items = Array.from(group.querySelectorAll('.file-item'))
    const selectedCount = items.filter(item => item.classList.contains('selected')).length
    const checkbox = $('.file-group-check', group)
    checkbox.checked = selectedCount > 0 && selectedCount === items.length
    checkbox.indeterminate = selectedCount > 0 && selectedCount < items.length
  })
}

export const rerenderCurrentFileGroups = () => {
  const selectedIds = new Set(Array.from($$('#app .file-item.selected'), item => Number(item.dataset.fileId)))
  const $app = $('#app')
  $app.replaceChildren()
  renderFileGroups(currentFiles, $app)
  $$('#app .file-item').forEach(item => item.classList.toggle('selected', selectedIds.has(Number(item.dataset.fileId))))
  changeCheckOpsStatus()
}

export const getSelectedFiles = () => {
  const $selectedItems = $$('#app div.file-item.selected')
  const fileIds = Array.from($selectedItems).map(item => +item.dataset.fileId)
  
  return {
      selectedFiles: currentFiles.filter(file => fileIds.includes(file.id)),
      "$selectedItems": $selectedItems
  }
}

export const changeCheckOpsStatus = () => {
    const selectedCount = $$('#app div.file-item.selected').length
    if(selectedCount === 0) {
        $('#ops > span.check').classList.remove('check-checked', 'check-part')   
    }else if(selectedCount === $$('#app div.file-item').length) {
        $('#ops > span.check').classList.add('check-checked')
        $('#ops > span.check').classList.remove('check-part')
    }else if(selectedCount > 0) {
        $('#ops > span.check').classList.remove('check-checked')
        $('#ops > span.check').classList.add('check-part')
    }
    updateGroupCheckStatus()
}

export const getCurrentFoldId = () => {
  return currentFoldId
}
