export interface Attempt {
  id: string
  question: string
  questionType?: string
  title: string
  day: string
  time: string
  passed: boolean | null
  tags?: string[]
  source: string
  homeworkId?: string
  homeworkTitle?: string
  teamId?: string
}

export function submissionUrl(record: Attempt, memberId: string, boundTeam?: string) {
  const valid = (value?: string) => !!value && /^[0-9]{1,24}$/.test(value)
  if (!valid(memberId) || !valid(record.id)) return
  const origin = 'https://www.acgo.cn/submitRecord/'
  const type = valid(record.questionType) ? record.questionType : '7'
  // Personal pages are keyed by submission. Ranking pages are keyed by question.
  if (record.source.includes('个人')) {
    return origin + 'problemset/' + record.id + '?userId=' + memberId + '&questionType=' + type
  }
  const team = record.teamId || boundTeam
  if (!valid(team) || !valid(record.homeworkId) || !valid(record.question)) return
  return origin + 'homeworkRanking/' + record.question + '?homeworkId=' + record.homeworkId +
    '&teamCode=' + team + '&userId=' + memberId + '&questionType=7'
}
