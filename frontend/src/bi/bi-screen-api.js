import { buildQuery, request, write } from './bi-dashboard-api.js'

const base = '/api/bi/screens'

export const biScreenApi = {
  tree: keyword => request(`${base}/tree${buildQuery({ keyword })}`),
  createFolder: body => write(`${base}/folders`, 'POST', body),
  updateFolder: (id, body) => write(`${base}/folders/${id}`, 'PUT', body),
  deleteFolder: id => write(`${base}/folders/${id}`, 'DELETE'),
  get: id => request(`${base}/${id}`),
  getPublished: id => request(`${base}/${id}/published`),
  restore: id => write(`${base}/${id}/restore`, 'POST'),
  create: body => write(base, 'POST', body),
  update: (id, body) => write(`${base}/${id}`, 'PUT', body),
  remove: id => write(`${base}/${id}`, 'DELETE'),
  publish: id => write(`${base}/${id}/publish`, 'POST'),
  unpublish: id => write(`${base}/${id}/unpublish`, 'POST'),
  queryChartData: body => write(`${base}/chart-data`, 'POST', body),
  queryFieldValues: body => write(`${base}/field-values`, 'POST', body),
}
