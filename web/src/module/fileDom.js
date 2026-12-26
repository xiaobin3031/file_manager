import { $, $$ } from '#utils/dom.js'
import { getFiles, refreshDirs, changeCheckOpsStatus, rememberCurrentScroll, rerenderCurrentFileGroups } from '#modules/file.js'
import { request, baseUrl } from '#utils/request.js'

export const buildFileDom = (file) => {
  const $file = document.createElement('div')
  $file.classList.add('file-item')
  $file.draggable = true
  $file.dataset.fileId = file.id
  $file.addEventListener('dragstart', (e) => {
    e.dataTransfer.setData('dragFileId', e.currentTarget.dataset.fileId)
  })
  $file.addEventListener('drop', async (e) => {
    const dragFileId = +e.dataTransfer.getData('dragFileId')
    const fileId = +e.currentTarget.dataset.fileId
    if(dragFileId == fileId) return
    const currentFiles = getFiles()
    let idx = currentFiles.findIndex(item => item.id === +dragFileId)
    if(idx === -1) return
    const [movedItem] = currentFiles.splice(idx, 1)
    let targetIdx = currentFiles.findIndex(item => item.id === fileId)
    if(idx === -1) return
    currentFiles.splice(targetIdx, 0, movedItem)

    const body = currentFiles.map((item, index) => ({
      id: item.id,
      fileFlag: item.fileFlag,
      sort: index
    }))
    await request('/ftp/sortFiles', {
      method: "POST",
      body: body
    })
    rerenderCurrentFileGroups()
  })
  $file.addEventListener('dragover', (e) => {
    e.preventDefault()
  })

  const bodyText = `
    <div class="file-sample">
      <div class="play-icon"></div>
    </div>
    <div class="file-info">
        <div class="file-name">${file.name}</div>
    </div>
  `
  $file.innerHTML = bodyText

  const $sample = $('.file-sample', $file)
  $sample.addEventListener('click', (e) => {
    $file.classList.toggle('selected')
    if(e.shiftKey) {
      if($file.classList.contains('selected')) {
        // 说明本次选中
        const $files = document.querySelectorAll('#app .file-item')
        let first = -1, last = -1;
        for(let i=0;i<$files.length;i++) {
          let $ff = $files[i];
          if($ff === $file) {
            first = i;
          }else if($ff.classList.contains('last-select')) {
            last = i;
          }
        }
        if(first > -1 && last > -1) {
          if(first > last) {
            let tmp = first;
            first = last;
            last = tmp;
          }
          for(let i=first;i<=last;i++) {
            $files[i].classList.add('selected')
          }
        }
      }
    }else{
      if($file.classList.contains('selected')) {
        document.querySelector('#app .file-item.last-select')?.classList.remove('last-select')
        $file.classList.add('last-select')
      }
    }
    changeCheckOpsStatus()
    e.preventDefault()
  })
  $('.play-icon', $file).addEventListener('click', (e)=> {
    e.stopPropagation()
    dblClickFile(file)
  })

  if(file.fileFlag) {
    $sample.style.backgroundImage = `url("${baseUrl}/file/sample/${file.id}.webp")`
  } 
  else $file.classList.add('dir')
  return $file
}

const dblClickFile = async (file) => {
  if(file.fileFlag) {
    const $a = document.createElement('a')
    if(isVideo(file)) {
      const playerWindow = window.open('about:blank', '_blank')
      if (!playerWindow) return
      try {
        const fileToken = await request('/ftp/prepareFile', {
          method: 'POST',
          body: { id: file.id, prepareForPlay: true }
        })
        if (!fileToken) {
          playerWindow.close()
          return
        }
        const params = new URLSearchParams({
          fileId: file.id,
          fileToken,
          name: file.name
        })
        playerWindow.location.href = new URL(`page/videoPlay.html?${params.toString()}`, window.location.href).href
      } catch (error) {
        playerWindow.close()
        throw error
      }
    }else if(isImage(file)) {
      // todo 图片预览
      window.open(`page/imagePreview.html?fileId=${file.id}`, '_blank')
    }else if(isPdf(file)) {
      // todo pdf预览
      let res = await request('/ftp/prepareFile', {
        method: "POST",
        body: {
          id: file.id, prepareForPlay: true
        }
      })
      window.open(`${baseUrl}/ftp/previewPdf/${res}`)
    }
  }else {
    rememberCurrentScroll()
    const res = await request(`/ftp/changeDir`, {
      method: "POST",
      body: {
        id: file.id
      }
    })
    let showDefault = true
    if(!!res.lastFile) {
      if(window.confirm('有观看历史，是否进入？')) {
        showDefault = false
        dblClickFile(res.lastFile)
      }
    }
    if(showDefault) {
      refreshDirs(res)
    }
  }
}

const isVideo = (file) => {
  return !!file.fileType && file.fileType.indexOf("video/") === 0;
}
const isImage = (file) => {
  return !!file.fileType && file.fileType.indexOf("image/") === 0;
}
const isPdf = (file) => {
  return !!file.fileType && file.fileType === 'application/pdf';
}

const changeAddType = (type) => {
  $('#file-add-body .tab-item.active')?.classList.remove('active')
  $(`#file-add-body .tab-item.tab-${type}`).classList.add('active')
}
