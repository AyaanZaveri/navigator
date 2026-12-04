const assert = require('node:assert/strict');
const {load}=require('./test-support/react-hooks.cjs');
const {installRetainedRailWheel}=load('lib/media/retained-rail-wheel.ts');
let listener, detached=false;
const viewport={
    scrollLeft:100, scrollWidth:7400,clientWidth:1000,
    addEventListener(type,fn,options){assert.equal(type,'wheel');assert.equal(options.passive,false);listener=fn;},
    removeEventListener(type,fn){assert.equal(type,'wheel');assert.equal(fn,listener);detached=true;},
};
const cleanup=installRetainedRailWheel(viewport);
function event(overrides){
    let prevented=false;
    listener({cancelable:true,defaultPrevented:false,deltaMode:0,deltaX:0,deltaY:0,ctrlKey:false,metaKey:false,shiftKey:false,
        preventDefault(){prevented=true;},...overrides});
    return prevented;
}
assert.equal(event({deltaX:620}),true);
assert.equal(viewport.scrollLeft,720,'Apply native wheel delta directly');
assert.equal(event({deltaX:-200,deltaY:20}),true);
assert.equal(viewport.scrollLeft,520);
assert.equal(event({deltaY:620}),false,'Vertical wheel events are left to the page');
assert.equal(event({deltaX:20,deltaY:30}),false,'Vertical-dominant diagonal passes through');
assert.equal(event({deltaX:80,ctrlKey:true}),false,'Do not intercept pinch zoom');
assert.equal(event({deltaX:80,cancelable:false}),false);
assert.equal(event({deltaY:2,shiftKey:true,deltaMode:1}),true);
assert.equal(viewport.scrollLeft,552);
assert.equal(event({deltaX:1,deltaMode:2}),true);
assert.equal(viewport.scrollLeft,1552);
viewport.scrollWidth=1000;
assert.equal(event({deltaX:200}),false,'A nonoverflowing row keeps normal wheel semantics');
cleanup();
assert.equal(detached,true);
console.log('PASS: synchronous macOS resume rail wheel, vertical and zoom pass-through, line/page deltas and listener cleanup');
