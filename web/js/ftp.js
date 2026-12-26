import '../css/ftp.css'
import { request, downloadFile } from '#utils/request.js'
import { $, $$ } from '#utils/dom.js'
import { is_enter } from '#utils/key_event.js'
import { buildFileDom } from '#modules/fileDom.js'
import { appendAddModal } from '#modules/addModal.js'
import { appendModifyModal } from '#modules/modifyModal.js'
import { appendMoveModal } from '#modules/moveModal.js'
import { appendMultiCheckModal } from '#modules/multiCheckModal.js'
import { refreshDirs, loadDirs, getFiles, setFils, rerenderCurrentFileGroups, getSelectedFiles, changeCheckOpsStatus, rememberCurrentScroll } from '#modules/file.js'

let recycleMode = false
let logsMode = false
let recycleRows = []
let logsPage = 1
let logsTotal = 0
const logsPageSize = 20

const selectedRecycleIds = () => Array.from($$('#app .recycle-item.selected'), item => Number(item.dataset.recycleId))
const selectedLogIds = () => Array.from($$('#app .log-select:checked'), item => Number(item.value))

const renderRecycleBin = (rows) => {
  recycleRows = rows || []
  const $app = $('#app')
  $app.replaceChildren()
  const groups = new Map()
  recycleRows.forEach(item => {
    if (!groups.has(item.batchId)) groups.set(item.batchId, [])
    groups.get(item.batchId).push(item)
  })
  for (const [batchId, items] of groups) {
    const $group = document.createElement('div')
    $group.className = 'recycle-batch'
    const deletedAt = items[0]?.deletedAt ? new Date(items[0].deletedAt).toLocaleString() : ''
    const $heading = document.createElement('div')
    $heading.className = 'recycle-batch-title'
    const $groupCheck = document.createElement('input')
    $groupCheck.type = 'checkbox'
    $groupCheck.className = 'recycle-batch-check'
    $groupCheck.setAttribute('aria-label', `全选删除时间 ${deletedAt} 的内容`)
    const $toggle = document.createElement('button')
    $toggle.type = 'button'
    $toggle.className = 'recycle-batch-toggle'
    $toggle.textContent = `删除时间：${deletedAt} · ${items.length}`
    const expandedByDefault = $app.querySelector('.recycle-batch') === null
    const contentId = `recycle-batch-content-${$app.querySelectorAll('.recycle-batch').length}`
    $toggle.setAttribute('aria-expanded', String(expandedByDefault))
    $toggle.setAttribute('aria-controls', contentId)
    const $content = document.createElement('div')
    $content.className = 'recycle-batch-content'
    $content.id = contentId
    $content.hidden = !expandedByDefault
    $group.classList.toggle('collapsed', !expandedByDefault)
    $toggle.addEventListener('click', () => {
      const expanded = $toggle.getAttribute('aria-expanded') === 'true'
      $toggle.setAttribute('aria-expanded', String(!expanded))
      $content.hidden = expanded
      $group.classList.toggle('collapsed', expanded)
    })
    $groupCheck.addEventListener('change', () => {
      $content.querySelectorAll('.recycle-item').forEach(row => {
        row.classList.toggle('selected', $groupCheck.checked)
        $('input', row).checked = $groupCheck.checked
      })
      updateRecycleGroupCheck($group, $groupCheck)
    })
    $heading.append($groupCheck, $toggle)
    $group.appendChild($heading)
    items.forEach(item => {
      const $row = document.createElement('div')
      $row.className = 'recycle-item'
      $row.dataset.recycleId = item.id
      const $check = document.createElement('input')
      $check.type = 'checkbox'
      $check.setAttribute('aria-label', `选择${item.originalName}`)
      const $name = document.createElement('span')
      $name.className = 'recycle-item-name'
      $name.textContent = item.originalName
      const $type = document.createElement('span')
      $type.className = 'recycle-item-type'
      $type.textContent = item.itemType === 'FOLDER' ? '文件夹' : '文件'
      const $expiry = document.createElement('span')
      $expiry.className = 'recycle-item-expiry'
      $expiry.textContent = item.expiresAt ? `保留至 ${new Date(item.expiresAt).toLocaleString()}` : ''
      $row.append($check, $name, $type, $expiry)
      $check.addEventListener('change', () => {
        $row.classList.toggle('selected', $check.checked)
        updateRecycleGroupCheck($group, $groupCheck)
      })
      $row.addEventListener('click', event => {
        if (event.target !== $check) $check.checked = !$check.checked
        $row.classList.toggle('selected', $check.checked)
        updateRecycleGroupCheck($group, $groupCheck)
      })
      $content.appendChild($row)
    })
    $group.appendChild($content)
    $app.appendChild($group)
  }
  if (recycleRows.length === 0) {
    const empty = document.createElement('div')
    empty.className = 'recycle-empty'
    empty.textContent = '回收站为空'
    $app.appendChild(empty)
  }
}

const updateRecycleGroupCheck = ($group, $checkbox) => {
  const rows = Array.from($group.querySelectorAll('.recycle-item'))
  const selectedCount = rows.filter(row => row.classList.contains('selected')).length
  $checkbox.checked = selectedCount > 0 && selectedCount === rows.length
  $checkbox.indeterminate = selectedCount > 0 && selectedCount < rows.length
}

const enterRecycleBin = async () => {
  const rows = await request('/ftp/recycle-bin')
  rememberCurrentScroll()
  recycleMode = true
  document.body.classList.add('recycle-mode')
  $('#ops > span.back').title = '返回'
  renderRecycleBin(rows)
}

const renderLogs = (data) => {
  const $app = $('#app')
  $app.replaceChildren()
  logsTotal = data?.total || 0
  const items = data?.items || []
  if (!items.length) {
    const empty = document.createElement('div')
    empty.className = 'logs-empty'
    empty.textContent = '暂无日志'
    $app.appendChild(empty)
  }
  items.forEach(log => {
    const row = document.createElement('article')
    row.className = 'log-item'
    const heading = document.createElement('div')
    heading.className = 'log-item-heading'
    const title = document.createElement('strong')
    title.textContent = log.title || '日志'
    const checkbox = document.createElement('input')
    checkbox.type = 'checkbox'
    checkbox.className = 'log-select'
    checkbox.value = log.id
    checkbox.setAttribute('aria-label', `选择日志 ${log.title || ''}`)
    const time = document.createElement('time')
    time.textContent = log.addTime ? new Date(log.addTime).toLocaleString() : ''
    heading.append(checkbox, title, time)
    const content = document.createElement('div')
    content.className = 'log-item-content'
    content.textContent = log.content || ''
    row.append(heading, content)
    $app.appendChild(row)
  })
  const totalPages = Math.max(1, Math.ceil((data?.total || 0) / logsPageSize))
  const pager = document.createElement('div')
  pager.className = 'logs-pager'
  const previous = document.createElement('button')
  previous.type = 'button'
  previous.textContent = '上一页'
  previous.disabled = logsPage <= 1
  previous.addEventListener('click', () => loadLogsPage(logsPage - 1))
  const status = document.createElement('span')
  status.textContent = `${logsPage} / ${totalPages}`
  const next = document.createElement('button')
  next.type = 'button'
  next.textContent = '下一页'
  next.disabled = logsPage >= totalPages
  next.addEventListener('click', () => loadLogsPage(logsPage + 1))
  pager.append(previous, status, next)
  $app.appendChild(pager)
}

const loadLogsPage = async (page) => {
  logsPage = page
  renderLogs(await request('/user/loadLogs', { body: { page, limit: logsPageSize } }))
}

const enterLogs = async () => {
  rememberCurrentScroll()
  logsMode = true
  document.body.classList.add('logs-mode')
  $('#ops > span.back').title = '返回'
  await loadLogsPage(1)
}

const leaveLogs = async () => {
  logsMode = false
  document.body.classList.remove('logs-mode')
  loadDirs()
}

const leaveRecycleBin = async () => {
  recycleMode = false
  recycleRows = []
  document.body.classList.remove('recycle-mode')
  loadDirs()
}

document.addEventListener('DOMContentLoaded', () => {
  loadDirs()

  $('#ops > span.back').addEventListener('click', async (e) => {
    e.stopPropagation()
    if (recycleMode) {
      await leaveRecycleBin()
      return
    }
    if (logsMode) {
      await leaveLogs()
      return
    }
    rememberCurrentScroll()
    let res = await request('/ftp/goBack')
    refreshDirs(res)
  })
  $('#recycle-button').addEventListener('click', enterRecycleBin)
  $('#logs-button').addEventListener('click', enterLogs)
  $('#ops > span.refresh').addEventListener('click', async (e) => {
    e.stopPropagation()
    if (logsMode) {
      await loadLogsPage(1)
      return
    }
    loadDirs()
  })
  $('#ops > span.add').addEventListener('click', (e) => {
    e.stopPropagation()
    appendAddModal();
  })
  $('#ops > span.move').addEventListener('click', async (e) => {
    e.stopPropagation()
    const {selectedFiles} = getSelectedFiles()
    if(!selectedFiles || selectedFiles.length === 0) return
    appendMoveModal()
  })
  $('#ops > span.check').addEventListener('click', (e) => { 
    e.stopPropagation()
    const classList = e.currentTarget.classList
    if(classList.contains('check-checked')) {
        $$('#app div.file-item.selected').forEach(item => item.classList.remove('selected'))
    }else{
        $$('#app div.file-item').forEach(item => item.classList.add('selected'))
    }
    changeCheckOpsStatus()
  })
  $('#ops > span.delete').addEventListener('click', async (e) => {
    e.stopPropagation()
    if (logsMode) {
      const ids = selectedLogIds()
      if (!ids.length) return window.alert('请选择要删除的日志')
      if (!window.confirm(`确定删除选中的 ${ids.length} 条日志吗？`)) return
      await request('/user/logs/delete', { method: 'POST', body: ids })
      await loadLogsPage(1)
      return
    }
    // 删除选中的文件或者目录
    const { selectedFiles } = getSelectedFiles()
    if(selectedFiles.length === 0) {
      alert('请选择要删除的文件或目录')
      return
    }
    if(confirm('确定要删除选中的文件或目录吗？')) {
      // 执行删除操作
      await request('/ftp/removeFile', {
        method: 'POST',
        body: {
            files: selectedFiles
        }
      })
      const removedIds = new Set(selectedFiles.map(file => file.id))
      setFils(getFiles().filter(file => !removedIds.has(file.id)))
      rerenderCurrentFileGroups()
      changeCheckOpsStatus()
    }
  })
  $('#ops > span.unzip').addEventListener('click', async (e) => {
    e.stopPropagation()
    const { selectedFiles, $selectedItems } = getSelectedFiles()
    if(selectedFiles.length === 0) return

    if (window.confirm('是否解压这些文件/文件夹')) {
      await request('/ftp/unzipFile', {
        method: 'POST',
        body: selectedFiles.map(item => item.id)
      })
      refreshDirs()
    } 
  })
  $('#ops > span.modify').addEventListener('click', async (e) => {
    e.stopPropagation()
    const { selectedFiles } = getSelectedFiles()
    if(!selectedFiles || selectedFiles.length === 0) return
    appendModifyModal()
  })
  $('#ops > span.sort').addEventListener('click', async (e) => {
    e.stopPropagation()
    await request('/ftp/sortFilesByNameAsc', {
      method: "POST"
    })
    loadDirs()
  })
  $('#ops > span.download').addEventListener('click', (e) => {
    const {selectedFiles} = getSelectedFiles()
    if(selectedFiles.length != 1) {
      window.alert("仅支持单个文件的下载")
      return
    }
    downloadFile(selectedFiles[0].id)
  })
  $('#ops > span.comic').addEventListener('click', async (e) => {
    const {selectedFiles} = getSelectedFiles()
    if(selectedFiles.length == 0) {
      window.alert("请选择要生成cbz的文件/文件夹")
      return
    }
    await request('/ftp/createCbz', {
      method: "POST",
      body: selectedFiles.map(item => item.id)
    })
    loadDirs()
  })
  $('#ops > span.merge').addEventListener('click', async (e) => {
    e.stopPropagation()
    const { selectedFiles } = getSelectedFiles()
    if (selectedFiles.length < 2) {
      window.alert('请选择至少两个视频文件')
      return
    }
    if (selectedFiles.some(file => !file.fileFlag || !file.fileType?.startsWith('video/'))) {
      window.alert('只能选择视频文件进行合并')
      return
    }
    if (!window.confirm(`将按当前排列顺序合并 ${selectedFiles.length} 个视频。是否继续？`)) return
    await request('/ftp/mergeVideos', {
      method: 'POST',
      body: { fileIds: selectedFiles.map(file => file.id) }
    })
    window.alert('合并任务已在后台开始，完成后刷新目录即可查看结果')
    loadDirs()
  })
  $('#ops > span.recycle-restore').addEventListener('click', async () => {
    const ids = selectedRecycleIds()
    if (!ids.length) return window.alert('请选择要恢复的文件或文件夹')
    await request('/ftp/recycle-bin/restore', { method: 'POST', body: ids })
    renderRecycleBin(await request('/ftp/recycle-bin'))
  })
  $('#ops > span.recycle-delete').addEventListener('click', async () => {
    const ids = selectedRecycleIds()
    if (!ids.length) return window.alert('请选择要彻底删除的文件或文件夹')
    if (!window.confirm(`确定彻底删除选中的 ${ids.length} 项吗？`)) return
    await request('/ftp/recycle-bin/delete', { method: 'POST', body: ids })
    renderRecycleBin(await request('/ftp/recycle-bin'))
  })
  $('#ops > span.recycle-clean').addEventListener('click', async () => {
    if (!recycleRows.length) return
    if (!window.confirm(`确定清空回收站中的 ${recycleRows.length} 项吗？`)) return
    await request('/ftp/recycle-bin/clean', { method: 'POST' })
    renderRecycleBin(await request('/ftp/recycle-bin'))
  })
  $('#ops > span.logs-clean').addEventListener('click', async () => {
    if (!logsTotal) return window.alert('当前没有日志')
    if (!window.confirm('确定删除所有日志吗？此操作不可撤销。')) return
    await request('/user/logs/clean', { method: 'POST' })
    await loadLogsPage(1)
  })
  $('#ops > span.multi_check').addEventListener('click', async (e) => {
    appendMultiCheckModal()
  })
})

const testDownloadUrl = (e) => {

}

