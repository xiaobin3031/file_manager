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

document.addEventListener('DOMContentLoaded', () => {
  loadDirs()

  $('#ops > span.back').addEventListener('click', async (e) => {
    e.stopPropagation()
    rememberCurrentScroll()
    let res = await request('/ftp/goBack')
    refreshDirs(res)
  })
  $('#ops > span.refresh').addEventListener('click', (e) => {
    e.stopPropagation()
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
  $('#ops > span.multi_check').addEventListener('click', async (e) => {
    appendMultiCheckModal()
  })
})

const testDownloadUrl = (e) => {

}

