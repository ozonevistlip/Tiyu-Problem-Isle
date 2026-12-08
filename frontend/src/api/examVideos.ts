import request from '@/utils/request'

export interface ExamType { id: number; name: string }
export interface ExamVideo { id: number; typeId: number; examYear: number; title: string }

const base = '/exam-videos'
export const examTypes = () => request.get<ExamType[]>(base + '/types')
export const addExamType = (name: string) => request.post<ExamType>(base + '/types', { name })
export const examVideos = () => request.get<ExamVideo[]>(base)
export const uploadExamVideo = (data: FormData) => request.post<ExamVideo>(base, data, { timeout: 600000 })
export const renameExamVideo = (id: number, title: string) => request.put<void>(base + '/' + id + '/title', { title })

export async function examStreamUrl(id: number) {
  const { ticket } = await request.get<{ ticket: string }>(base + '/' + id + '/ticket')
  return (import.meta.env.VITE_API_BASE_URL || '/api') + base + '/stream/' + encodeURIComponent(ticket)
}
