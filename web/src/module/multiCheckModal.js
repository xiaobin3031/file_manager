import { $, $$ } from '#utils/dom.js'
import { request } from '#utils/request.js'
import { showModal, hideModal } from '#components/modal.js'
import { getSelectedFiles } from '#modules/file.js'

let $modal = null

export const appendMultiCheckModal = async () => {
  const $body = await buildMoveModalBody()
  $modal = showModal('批量选择', $body, null)
}

const buildMoveModalBody = async () => {
  const $body = document.createElement('div')
  $body.id = 'file-multi-check-body'
  
  const bodyText = `
  <div>
      <label><input type="radio" name="checkType" value="1"/>按名字</label>
      <label><input type="radio" name="checkType" value="2" />按扩展名</label>
  <div>
  `
  return $body
}
