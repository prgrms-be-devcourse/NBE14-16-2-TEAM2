// Keep this list aligned with .github/workflows/jira-checks.yml.
const headerPattern = /^\[HEDGEV2-[1-9]\d*\] ?(?:feat|fix|refactor|docs|test|chore): \S.*$/u;

export default {
  defaultIgnores: false,
  plugins: [
    {
      rules: {
        'hedgev2-header': ({ header }) => [
          headerPattern.test(header ?? ''),
          '형식: [HEDGEV2-번호] feat: 설명 (feat, fix, refactor, docs, test, chore)',
        ],
      },
    },
  ],
  rules: {
    'hedgev2-header': [2, 'always'],
  },
};
