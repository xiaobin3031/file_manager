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

  for(let i=0;i<files.length;i++) {
    const file = files[i]
    $app.appendChild(buildFileDom(file, currentFiles))
  }

  const $section = $('section')
  if ($section) $section.scrollTop = scrollPositions.get(foldKey) || 0

  if(dirs.path) {
    const breadText = dirs.path.map(p => {
      return `<span class="path">${p}</span>`
    })
    $('#bread').innerHTML = `/${breadText.join('/')}`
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
}

export const getCurrentFoldId = () => {
  return currentFoldId
}
