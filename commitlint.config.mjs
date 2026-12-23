// Keep this list aligned with .github/workflows/jira-checks.yml.
const headerPattern = /^\[HEDGE-[1-9]\d*\] ?(?:feat|fix|refactor|docs|test|chore): \S.*$/u;

export default {
  defaultIgnores: false,
  plugins: [
    {
      rules: {
        'hedge-header': ({ header }) => [
          headerPattern.test(header ?? ''),
          '형식: [HEDGE-번호] feat: 설명 (feat, fix, refactor, docs, test, chore)',
        ],
      },
    },
  ],
  rules: {
    'hedge-header': [2, 'always'],
  },
};
