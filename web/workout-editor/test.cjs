/* Optional, dependency-free: node web/workout-editor/test.cjs [fixture-directory] */
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const html = fs.readFileSync(path.join(__dirname, 'index.html'), 'utf8');
const context = vm.createContext({});
vm.runInContext(html.match(/<script id="workout-core">([\s\S]*?)<\/script>/)[1], context);
const api = context.WorkoutEditor;
const plain = value => JSON.parse(JSON.stringify(value));
let checks = 0;
function test(name, fn) { fn(); checks++; console.log(`PASS ${name}`); }
function valid(text) {
  const result = plain(api.parse(text));
  assert.deepEqual(result.errors, [], text);
  assert.ok(result.workout, text);
  return result.workout;
}
function invalid(text, line, message) {
  const result = plain(api.parse(text));
  assert.equal(result.workout, null, text);
  assert.ok(result.errors.some(e => e.line === line && (!message || e.message === message)), text);
}
test('all end conditions', () => {
  for (const [end, type, value] of [
    ['1h', 'time', 3600], ['10m', 'time', 600], ['30s', 'time', 30],
    ['1h2m30s', 'time', 3750], ['1.5m', 'time', 90], ["5'", 'time', 300], ['30"', 'time', 30],
    ['1\'30"', 'time', 90], ['400mtr', 'distance', 400], ['2km', 'distance', 2000],
    ['0.4km', 'distance', 400], ['1mi', 'distance', 1609.344], ['lap', 'lap', null]
  ]) assert.deepEqual(valid(`- Run ${end}`).items[0].end, { type, value });
});
test('all targets and cadence', () => {
  for (const target of ['Z2 HR', 'Z2-Z3 HR', '75-80% HR', '90-95% LTHR', '150-160bpm',
    '<150bpm', '>170bpm', 'Z3 Pace', 'Z2-Z3 Pace', '95-100% Pace', '4:10/km Pace',
    '4:05/km-4:15/km Pace', '5:00 Pace', '8:00/mi Pace']) {
    const step = valid(`- 10m ${target} 175-185rpm`).items[0];
    assert.ok(step.target, target);
    assert.deepEqual(step.cadence, { low: 175, high: 185 });
  }
  assert.equal(valid('- 1m 180spm').items[0].target, null);
});
test('example expansion, sections and intensity', () => {
  const workout = valid(api.examples.threshold);
  assert.equal(workout.name, 'Threshold 3x2km');
  const steps = plain(api.expand(workout));
  assert.equal(steps.length, 9);
  assert.equal(steps[0].intensity, 'WARMUP');
  assert.equal(steps[3].repeatIndex, 2);
  assert.equal(steps[4].intensity, 'RECOVERY');
  assert.equal(steps[7].intensity, 'COOLDOWN');
  for (const [cue, intensity] of [['warm up', 'WARMUP'], ['riscaldamento', 'WARMUP'],
    ['cool down', 'COOLDOWN'], ['defaticamento', 'COOLDOWN'], ['recover', 'RECOVERY'],
    ['rec', 'RECOVERY'], ['recupero', 'RECOVERY'], ['rest', 'REST'], ['riposo', 'REST'], ['pausa', 'REST']])
    assert.equal(valid(`- ${cue} 1m`).items[0].intensity, intensity);
  assert.equal(valid('Warmup\n- Recovery 1m').items[0].intensity, 'RECOVERY');
  assert.equal(valid('- Record 1m').items[0].intensity, 'ACTIVE');
});
test('rejections are atomic and line numbered', () => {
  for (const text of ['- 0s', '- -1m', '- 1m mystery', '- 1m Z6 HR',
    '- 1m 5:99 Pace',
    '- 1m 0% HR', '- 1m 0spm', '- 1m Z2 HR Z3 Pace', '- 1m 200w', '- 1m 90%',
    '- 1m ramp 90-100% Pace', '- 1m freeride', '- cue <!> 1m', '- no duration',
    '0x\n- 1m', '101x\n- 1m', '2x\n3x\n- 1m', '2x\n\n- 1m']) {
    const result = plain(api.parse(text));
    assert.equal(result.workout, null, text);
    assert.ok(result.errors.length, text);
  }
  invalid('- 1m\n- 0s', 2);
  invalid('name: Example\n\n- 1m\n- 2m freeride', 4);
});
test('Kotlin normalization, ordering and exact error messages', () => {
  assert.deepEqual(valid('- 1m Z3-Z2 Pace').items[0].target, {type:'paceZone',low:2,high:3});
  assert.deepEqual(valid('- 1m 160-150bpm').items[0].target, {type:'bpm',low:150,high:160});
  assert.equal(valid('- 1m 180spm 4:30 Pace').items[0].target.low,270);
  assert.equal(valid('- 1m 8:00-7:00/mi Pace').items[0].target.low,420/1.609344);
  assert.equal(valid('2x\n- 1m\nCooldown\n- 2m').items.length,2);
  const cases = {
    '': 'Missing duration, distance or lap',
    '10m Z2': "Power targets are not supported: 'Z2' (add HR or Pace)",
    '10m 75%': "Power targets are not supported: '75%' (add HR or Pace)",
    '10m 200w': "Power targets are not supported: '200w'",
    '10m ramp 50-75% HR': 'Ramps are not supported',
    '10m freeride': 'freeride is not supported',
    '10m 75% HR <!> push': 'Timed prompts (<!>) are not supported',
    '10m easy': "Unrecognised 'easy'",
    '10m 5m': "Unrecognised '5m'",
    '10m Z2 HR Z3 Pace': 'Only one target per step',
    '10m 170spm 180spm': 'Only one cadence per step',
    '10m Z6 HR': "Zones are Z1 to Z5: 'Z6'",
    '10m Z0-Z2 Pace': "Zones are Z1 to Z5: 'Z0-Z2'",
    '10m foo HR': "Invalid HR target 'foo'",
    '10m 4:00/km LTHR': "Invalid LTHR target '4:00/km'",
    '10m fast Pace': "Invalid pace target 'fast'",
    '10m 0% HR': "Percentages must be in 1..200: '0%'",
    '10m 4:75/km Pace': "Invalid pace '4:75/km'",
    '10m 0:30/km Pace': "Pace must be between 1:00 and 30:00 per km: '0:30/km'",
    '10m 10-500bpm': "Heart rate must be in 30..250 bpm: '10-500bpm'",
    '10m 5-400spm': "Cadence must be in 30..300 spm: '5-400spm'",
    '0m': "Duration must be positive: '0m'",
    '0km': "Distance must be positive: '0km'",
    '1.25s': "Duration must be whole seconds: '1.25s'",
    '25h': "Duration must be at most 24h: '25h'",
    '1001km': "Distance must be at most 1000km: '1001km'"
  };
  for (const [step,message] of Object.entries(cases)) invalid('- '+step,1,message);
  invalid('3x\n\n- 10m',1,'Repeat has no steps');
  invalid('- 1m\nname: late',2,'name: must be the first line');
});
test('profile resolution and incomplete totals', () => {
  const step = target => valid(`- 10m ${target}`).items[0];
  assert.equal(api.resolve(step('Z2 HR').target, {}).warning, 'Set max HR to resolve this target.');
  assert.deepEqual(plain(api.resolve(step('Z2 HR').target, {maxHr: 200})), {low: 120, high: 139, unit: 'bpm'});
  assert.deepEqual(plain(api.resolve(step('90-95% LTHR').target, {lthr: 180})), {low: 162, high: 171, unit: 'bpm'});
  assert.equal(api.resolve(step('95-100% Pace').target, {pace: 300}).low, 300);
  assert.equal(api.resolve(step('Z1 Pace').target, {pace: 300}).high, null);
  const total = plain(api.totals(api.expand(valid('- 10m 5:00 Pace\n- 1km 5:00 Pace\n- lap'))));
  assert.equal(total.seconds, 900);
  assert.equal(total.meters, 3000);
  assert.equal(total.unknownTime, 1);
  assert.equal(total.unknownDistance, 1);
  assert.equal(total.estimatedTime, true);
  assert.equal(total.estimatedDistance, true);
});
test('completions and snippets parse', () => {
  for (const text of Object.values(api.examples)) valid(text);
  for (const token of ['m', 's', 'mtr', 'km', 'lap', '% LTHR', '% Pace', '/km Pace', 'bpm', 'spm'])
    assert.ok(api.completions.includes(token), token);
  assert.ok(api.highlight('<img src=x>', []).includes('&lt;img'));
  assert.ok(api.highlight('- 1m', [{line: 1, message: 'Bad'}]).includes('error'));
  for (const [prefix,choice,result] of [['- 10','m','- 10m'],['- 1h2','m','- 1h2m'],
    ['- 1m Z2','Z2 HR','- 1m Z2 HR'],['- 1m 90-95%','% LTHR','- 1m 90-95% LTHR'],
    ['- 1m 4:10','/km Pace','- 1m 4:10/km Pace']]) {
    const context=api.completionContext(prefix,prefix.length);
    assert.ok(api.suggestions(context).includes(choice), prefix);
    assert.equal(prefix.slice(0,context.start)+choice,result);
  }
});

test('highlight preserves source characters and empty lines in the editing layer', () => {
  const source='Warmup\n\t- Easy 1m Z2 HR\n\n- lap\n';
  const highlighted=api.highlight(source,[{line:4,message:'Bad'}]);
  assert.ok(highlighted.includes('data-line="4"'), 'Line numbers belong to their source lines');
  const text=highlighted.replace(/<\/span>(?=<span class="source-line)/g,'\n').replace(/<[^>]+>/g,'').replace(/&gt;/g,'>').replace(/&lt;/g,'<').replace(/&quot;/g,'"').replace(/&#39;/g,"'").replace(/&amp;/g,'&');
  assert.equal(text,source);
  assert.equal((highlighted.match(/class="source-line/g)||[]).length,5);
});
test('caret completion replaces the whole token, including a suffix after the caret', () => {
  for (const [source,pos,choice,expected] of [
    ['- 10mi',4,'mtr','- 10mtr'],
    ['- 1m Z2 HR',7,'Z3 Pace','- 1m Z3 Pace'],
    ['- 1m Z2 H',9,'HR','- 1m Z2 HR'],
    ['- 1m 90-95% LTHR',11,'% Pace','- 1m 90-95% Pace'],
    ['- 1m 4:10/km Pace',9,'/mi Pace','- 1m 4:10/mi Pace']
  ]) {
    const context=api.completionContext(source,pos);
    const edit=api.completionEdit(source,context,choice);
    assert.equal(source.slice(0,edit.start)+edit.text+source.slice(edit.end),expected);
  }
  assert.deepEqual(plain(api.suggestions(api.completionContext('- 1m Z2 H',9))),['HR']);
});
test('threshold percentages resolve as speed, with reversed pace bounds', () => {
  const result=plain(api.resolve(valid('- 1m 95-105% Pace').items[0].target,{pace:300}));
  assert.equal(result.low,300/1.05);
  assert.equal(result.high,300/0.95);
});

// Every shared fixture is discovered recursively; never silently skip an unknown schema.
const fixtures = process.argv[2] || path.resolve(__dirname, '../../testdata/workouts');
assert.ok(fs.existsSync(fixtures),`Fixture directory does not exist: ${fixtures}`);
function walk(dir) {
  return fs.readdirSync(dir, {withFileTypes: true}).flatMap(entry => {
    const file = path.join(dir, entry.name);
    return entry.isDirectory() ? walk(file) : file.endsWith('.txt') ? [file] : [];
  });
}
if (fs.existsSync(fixtures)) {
  const files=walk(fixtures);
  const paired=files.map(file=>file.replace(/\.txt$/,file.includes(`${path.sep}errors${path.sep}`)?'.errors':'.json'));
  for(const file of paired) assert.ok(fs.existsSync(file),`Missing fixture expectation: ${file}`);
  function expectations(dir) {
    return fs.readdirSync(dir,{withFileTypes:true}).flatMap(entry=> {
      const file=path.join(dir,entry.name);
      return entry.isDirectory()?expectations(file):/\.(json|errors)$/.test(file)?[file]:[];
    });
  }
  assert.deepEqual(expectations(fixtures).sort(),paired.sort(),'Every expectation must have a text fixture');
  assert.ok(files.length,`No workout fixtures found in ${fixtures}`);
  for (const file of files) test(path.relative(fixtures, file), () => {
    const actual = plain(api.parse(fs.readFileSync(file, 'utf8'), path.basename(file, '.txt')));
    const errorFile=file.replace(/\.txt$/, '.errors');
    if (fs.existsSync(errorFile)) {
      const expected=fs.readFileSync(errorFile,'utf8').trim().split(/\r?\n/);
      assert.equal(actual.workout,null);
      assert.deepEqual(actual.errors.map(e=>`${e.line}: ${e.message}`),expected);
    } else {
      const expected=JSON.parse(fs.readFileSync(file.replace(/\.txt$/, '.json'),'utf8'));
      assert.deepEqual(actual.errors,[]);
      const model=plain(api.toModel(actual.workout));
      function compare(a,b,location='workout') {
        if(typeof b==='number') assert.ok(typeof a==='number'&&Math.abs(a-b)<1e-9, `${location}: ${a} != ${b}`);
        else if(b&&typeof b==='object') {
          assert.ok(a&&typeof a==='object',location);
          assert.deepEqual(Object.keys(a).sort(),Object.keys(b).sort(),location);
          for(const key of Object.keys(b))compare(a[key],b[key],`${location}.${key}`);
        } else assert.equal(a,b,location);
      }
      compare(model,expected);
      const expanded=plain(api.expand(actual.workout)).map(s=>({
        step:plain(api.toModel({name:'Expanded',items:[s]})).items[0],
        repeatIndex:s.repeatIndex,repeatCount:s.repeatCount
      }));
      const expectedExpanded=expected.items.flatMap(item=>{
        if(item.type!=='repeat')return [{step:item,repeatIndex:null,repeatCount:null}];
        return Array.from({length:item.count},(_,i)=>item.steps.map(step=>({
          step:{type:'step',...step},repeatIndex:i+1,repeatCount:item.count
        }))).flat();
      });
      compare(expanded,expectedExpanded,'expanded');
    }
  });
}
console.log(`${checks} checks passed.`);
